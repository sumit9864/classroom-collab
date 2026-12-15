package com.classroom.server;

import com.classroom.model.Message;
import com.classroom.model.MessageType;
import com.classroom.util.NetworkUtil;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.Socket;
import java.util.concurrent.LinkedBlockingQueue;

public class ClientHandler implements Runnable {

    /**
     * Capacity of the per-client outbound send queue.
     * Each message is typically 1–256 KB. At 200 capacity this is ~50 MB worst case
     * per client (for file chunks). If a slow client cannot drain its queue fast enough,
     * offer() returns false and the dispatch thread marks the client for disconnection.
     * This prevents a single slow student from stalling all other students (head-of-line
     * blocking) — the core motivation for Fix B.
     */
    public static final int SEND_QUEUE_CAPACITY = 200;

    private final Socket socket;
    private final TeacherServer server;
    private ObjectOutputStream out;
    private ObjectInputStream in;
    private String studentName;
    private volatile boolean active = true;
    private volatile boolean ending;

    boolean isActive() { return active && !ending; }
    // Only the dispatcher reads this timestamp. Give a slow connection a grace
    // period instead of dropping a chunk or stalling all file transfers indefinitely.
    private long congestedSince;
    boolean canAcceptFileData() {
        if (sendQueue.remainingCapacity() > 16 || !isActive()) {
            congestedSince = 0;
            return true;
        }
        long now = System.nanoTime();
        if (congestedSince == 0) congestedSince = now;
        if (now - congestedSince > java.util.concurrent.TimeUnit.SECONDS.toNanos(15)) {
            shutdown();
            return true;
        }
        return false;
    }

    /**
     * Per-client outbound message queue. The dispatch thread (and addClient state sync)
     * enqueue messages here via {@link #enqueue(Message)}. The private {@code sendThread}
     * is the sole consumer and the sole writer of the ObjectOutputStream — no
     * synchronization on OOS is needed because only one thread ever touches it.
     */
    private final LinkedBlockingQueue<Message> sendQueue =
            new LinkedBlockingQueue<>(SEND_QUEUE_CAPACITY);

    /**
     * Writer thread that drains {@link #sendQueue} and writes each message to this
     * client's OOS. Started after the join request has been accepted.
     * Exits on disconnect, shutdown or write failure.
     */
    private Thread sendThread;

    public ClientHandler(Socket socket, TeacherServer server) {
        this.socket = socket;
        this.server = server;
    }

    @Override
    public void run() {
        try {
            // Perform the bounded handshake on a worker, never in the accept loop.
            socket.setSoTimeout(5000);
            out = NetworkUtil.createOutputStream(socket);
            in = NetworkUtil.createInputStream(socket);
            // First message must be AUTH_REQUEST
            Message authMsg = NetworkUtil.readMessage(in);
            if (authMsg == null || authMsg.getType() != MessageType.AUTH_REQUEST) {
                System.err.println("[ClientHandler] Expected AUTH_REQUEST, got: "
                        + (authMsg != null ? authMsg.getType() : "null"));
                return;
            }

            studentName = authMsg.getSenderName();
            if (studentName == null || studentName.isBlank()) return;
            studentName = studentName.trim();
            if ("Teacher".equalsIgnoreCase(studentName) || "Teacher_PPT".equalsIgnoreCase(studentName)) return;
            socket.setSoTimeout(0);
            System.out.println("[ClientHandler] AUTH_REQUEST from: " + studentName);

            // Start the per-client send thread BEFORE sending AUTH_SUCCESS so that
            // any state-sync messages queued by addClient() are drained promptly.
            startSendThread();

            // Confirm authentication — goes through the send queue like everything else
            enqueue(new Message(MessageType.AUTH_SUCCESS, null, "Teacher"));
            server.addClient(this);

            // Main read loop
            while (active) {
                Message msg = NetworkUtil.readMessage(in);
                if (msg == null) {
                    break; // client disconnected
                }
                handle(msg);
            }
        } catch (IOException ex) {
            if (active) System.err.println("[ClientHandler] Join failed: " + ex.getMessage());
        } finally {
            shutdown();
            server.removeClient(this);
            if (studentName != null) System.out.println("[ClientHandler] " + studentName + " disconnected.");
        }
    }

    /**
     * Enqueues a message for delivery to this student.
     * Non-blocking — returns true if the message was accepted, false if the queue is full.
     * Called from:
     *   - The dispatch thread (broadcasts and initial state sync)
     *   - The ClientHandler pool thread during the handshake
     * Both callers are safe because LinkedBlockingQueue.offer() is thread-safe.
     */
    public boolean enqueue(Message msg) {
        return active && !ending && sendQueue.offer(msg);
    }

    public String getStudentName() {
        return studentName;
    }

    /**
     * Handles an incoming message from this student.
     * DISCONNECT exits the run loop; everything else is stubbed for future phases.
     */
    private void handle(Message msg) {
        switch (msg.getType()) {
            case DISCONNECT:
                active = false;
                break;
            default:
                System.out.println("[ClientHandler] Unhandled message type: " + msg.getType()
                        + " from " + studentName);
                // Students are read-only. We do not expect incoming sync messages from them.
                break;
        }
    }

    /**
     * Starts the per-client send thread. The thread drains the sendQueue and writes
     * each message to the ObjectOutputStream. It is the ONLY thread that ever writes
     * to this client's OOS — no synchronized block is needed.
     *
     * On any IOException the thread logs the error, marks the client inactive,
     * and exits. The read-loop in run() will detect the inactive flag or the
     * broken socket and clean up.
     */
    private void startSendThread() {
        sendThread = new Thread(() -> {
            try {
                while (active) {
                    Message msg = sendQueue.take();
                    if (!NetworkUtil.sendMessage(out, msg) || msg.getType() == MessageType.DISCONNECT) break;
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                shutdown();
            }
        }, "send-" + studentName);
        // Keep the last DISCONNECT writer alive briefly as the stage closes.
        // endSession() bounds this with a two-second socket-close deadline.
        sendThread.setDaemon(false);
        sendThread.start();
    }

    /** Let the one writer flush DISCONNECT, with a deadline for stalled peers. */
    void endSession() {
        ending = true;
        if (sendThread == null || !active) {
            shutdown();
            return;
        }
        sendQueue.clear();
        sendQueue.offer(new Message(MessageType.DISCONNECT, null, "Teacher"));
        java.util.concurrent.CompletableFuture.delayedExecutor(2, java.util.concurrent.TimeUnit.SECONDS)
                .execute(this::shutdown);
    }

    public void shutdown() {
        active = false;
        try { socket.close(); } catch (IOException ignored) { }
        if (sendThread != null && sendThread != Thread.currentThread()) sendThread.interrupt();
    }
}
