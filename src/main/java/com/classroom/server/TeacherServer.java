package com.classroom.server;

import com.classroom.model.Message;
import com.classroom.model.MessageType;
import javafx.application.Platform;
import java.io.IOException;
import java.net.BindException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public class TeacherServer {

    // ── Configurable capacity constants ───────────────────────────────────────
    /**
     * Maximum number of concurrent ClientHandler threads.
     * Set slightly above the expected max class size so a burst of simultaneous
     * reconnects is absorbed by the pool queue rather than spawning unlimited threads.
     */
    public static final int MAX_HANDLER_THREADS = 60;

    /**
     * Capacity of the high-priority general dispatch queue.
     * Covers all non-file messages: strokes, shapes, code, PPT nav, heartbeat, undo/redo.
     * A full queue is logged. The JavaFX application thread must never wait for I/O.
     */
    public static final int MAX_DISPATCH_QUEUE = 300;

    /**
     * Capacity of the low-priority file chunk queue.
     * Each FILE_CHUNK message carries a 256 KB byte[]. At 200 capacity: max 50 MB of
     * pending heap during large concurrent transfers. sendFileAsync() uses the BLOCKING
     * broadcastFileChunk() so file sender threads stall when this fills — preventing
     * the heap explosion that an unbounded queue causes with 5 concurrent large files.
     */
    public static final int MAX_FILE_CHUNK_QUEUE = 200;

    private final int port;
    private final java.util.Set<ClientHandler> sessions = ConcurrentHashMap.newKeySet();
    private Supplier<Message> tabStateSupplier;
    public void setTabStateSupplier(Supplier<Message> supplier) { tabStateSupplier = supplier; }
    private ServerSocket serverSocket;
    private final List<ClientHandler> clients;  // synchronized list
    private volatile boolean running;
    private final Runnable onClientListChanged; // UI callback — called on every join/leave
    private Supplier<Message> stateSupplier;       // provides FULL_STATE snapshot for whiteboard
    private Supplier<Message> pptStateSupplier;    // provides current PPT slide
    private Supplier<Message> pptWhiteboardStateSupplier; // provides FULL_STATE for PPT whiteboard
    private Supplier<Message> codeStateSupplier;  // provides last shared CodeData for late-join

    // Async broadcast infrastructure
    /**
     * HIGH priority queue: all non-file messages (strokes, shapes, code, PPT, tab sync,
     * heartbeat, undo/redo). Bounded to prevent OOM from runaway producers.
     * broadcast() uses non-blocking offer() — drops silently if full (extremely rare).
     */
    private final LinkedBlockingQueue<Runnable> dispatchQueue =
            new LinkedBlockingQueue<>(MAX_DISPATCH_QUEUE);

    /**
     * LOW priority queue: FILE_SHARE_START, FILE_CHUNK, FILE_SHARE_COMPLETE only.
     * Bounded — broadcastFileChunk() BLOCKS the file sender thread when full,
     * providing backpressure that prevents heap explosion during large concurrent transfers.
     * Drained one message per dispatch loop cycle after the high-priority queue is empty.
     */
    private final LinkedBlockingQueue<Message> fileChunkQueue =
            new LinkedBlockingQueue<>(MAX_FILE_CHUNK_QUEUE);

    /**
     * Semaphore used to wake the dispatch thread immediately when a new message
     * is enqueued in any of the three queues (latestProgressMap, dispatchQueue,
     * fileChunkQueue). Each enqueue releases one permit; the dispatch thread acquires
     * one permit per loop iteration. This replaces the old poll(1ms) busy-loop:
     * - Zero CPU spin when queues are empty.
     * - Sub-millisecond wake latency instead of up to 1ms polling jitter.
     */
    private final java.util.concurrent.Semaphore dispatchSignal =
            new java.util.concurrent.Semaphore(0);

    private final ConcurrentHashMap<String, Message> latestProgressMap =
            new ConcurrentHashMap<>();

    private Thread dispatchThread;
    private Thread heartbeatThread;

    /**
     * Bounded thread pool for ClientHandler instances.
     * Capped at MAX_HANDLER_THREADS to prevent unbounded thread creation on repeated
     * or rapid reconnections. All threads are daemon threads so they do not prevent
     * JVM shutdown when the teacher closes the session.
     */
    private final ExecutorService handlerPool = Executors.newFixedThreadPool(
        MAX_HANDLER_THREADS,
        r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }
    );

    public TeacherServer(int port, Runnable onClientListChanged) {
        this.port = port;
        this.onClientListChanged = onClientListChanged;
        this.clients = Collections.synchronizedList(new ArrayList<>());
    }

    /** Set after construction, once the WhiteboardPane exists in TeacherUI. */
    public void setStateSupplier(Supplier<Message> stateSupplier) {
        this.stateSupplier = stateSupplier;
    }

    /** Set after construction, once PptService is initialised in TeacherUI. */
    public void setPptStateSupplier(Supplier<Message> pptStateSupplier) {
        this.pptStateSupplier = pptStateSupplier;
    }

    public void setPptWhiteboardStateSupplier(Supplier<Message> pptWhiteboardStateSupplier) {
        this.pptWhiteboardStateSupplier = pptWhiteboardStateSupplier;
    }

    /** Set after construction, once codeEditor TextArea exists in TeacherUI. */
    public void setCodeStateSupplier(Supplier<Message> codeStateSupplier) {
        this.codeStateSupplier = codeStateSupplier;
    }

    /**
     * Opens a ServerSocket and starts a daemon accept-loop thread.
     * Each accepted connection spawns a new ClientHandler thread.
     */
    public void start() throws IOException {
        try {
            serverSocket = new ServerSocket(port);
        } catch (BindException e) {
            throw new IOException("Port " + port + " is already in use. Choose a different port.", e);
        }
        running = true;
        Thread acceptThread = new Thread(() -> {
            System.out.println("[TeacherServer] Listening on port " + getPort()
                    + " (max clients: " + MAX_HANDLER_THREADS + ")");
            while (running) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    ClientHandler handler = new ClientHandler(clientSocket, this);
                    if (!running || sessions.size() >= MAX_HANDLER_THREADS) {
                        handler.shutdown();
                        continue;
                    }
                    sessions.add(handler);
                    try {
                        handlerPool.execute(handler);
                    } catch (java.util.concurrent.RejectedExecutionException stopped) {
                        sessions.remove(handler);
                        handler.shutdown();
                    }
                } catch (IOException e) {
                    if (running) {
                        System.err.println("[TeacherServer] Accept error: " + e.getMessage());
                    }
                }
            }
        });
        acceptThread.setDaemon(true);
        acceptThread.start();

        dispatchThread = new Thread(() -> {
            while (running) {
                // Wait for a signal that something was enqueued (sub-ms wake latency).
                // The timeout also allows file delivery to resume as clients drain.
                try {
                    dispatchSignal.tryAcquire(5, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }

                // Atomically claim the newest preview without discarding a concurrent update.
                for (String key : latestProgressMap.keySet()) {
                    Message preview = latestProgressMap.remove(key);
                    if (preview != null) doSendAll(preview);
                }
                Runnable event;
                while ((event = dispatchQueue.poll()) != null) event.run();

                // Leave room for drawing messages while file traffic is heavy.
                if (!fileChunkQueue.isEmpty()) {
                    boolean ready;
                    synchronized (clients) {
                        ready = clients.stream().allMatch(ClientHandler::canAcceptFileData);
                    }
                    if (ready) {
                        Message chunk = fileChunkQueue.poll();
                        if (chunk != null) doSendAll(chunk);
                    }
                }
            }
        });
        dispatchThread.setDaemon(true);
        dispatchThread.setName("broadcast-dispatch");
        dispatchThread.start();

        heartbeatThread = new Thread(() -> {
            while (running) {
                try {
                    Thread.sleep(30_000); // 30 seconds
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (running) {
                    broadcast(new Message(MessageType.HEARTBEAT, null, "Teacher"));
                }
            }
        });
        heartbeatThread.setDaemon(true);
        heartbeatThread.setName("heartbeat");
        heartbeatThread.start();
    }

    /** Release the listening socket immediately, then let each writer finish its own session. */
    public synchronized void stop() {
        if (!running) return;
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException e) {
            System.err.println("[TeacherServer] Error closing server socket: " + e.getMessage());
        }
        if (dispatchThread != null) dispatchThread.interrupt();
        if (heartbeatThread != null) heartbeatThread.interrupt();
        handlerPool.shutdown();
        sessions.forEach(ClientHandler::endSession);
        dispatchQueue.clear();
        fileChunkQueue.clear();
        latestProgressMap.clear();
    }

    /**
     * Distributes a message to all connected clients via their per-client send queues.
     * This method performs NO I/O — it only calls client.enqueue() which is a non-blocking
     * LinkedBlockingQueue.offer(). Each client's private send thread handles the actual
     * ObjectOutputStream write, so a slow client never blocks delivery to other clients.
     *
     * If a client's queue is full (offer() returns false), the client is considered
     * overloaded and is disconnected gracefully. This prevents unbounded memory growth
     * for a client that cannot keep up.
     *
     * Called only from the dispatch thread — never from the FX thread.
     */
    private void doSendAll(Message msg) {
        List<ClientHandler> snapshot;
        synchronized (clients) {
            snapshot = new ArrayList<>(clients);
        }
        List<ClientHandler> failed = new ArrayList<>();
        for (ClientHandler client : snapshot) {
            if (!client.isActive()) continue;
            boolean accepted = client.enqueue(msg);
            if (!accepted) {
                System.err.println("[TeacherServer] Send queue full for "
                        + client.getStudentName() + " — disconnecting.");
                client.shutdown();
                failed.add(client);
            }
        }
        if (!failed.isEmpty()) {
            synchronized (clients) { clients.removeAll(failed); }
            Platform.runLater(onClientListChanged);
        }
    }

    /**
     * Enqueues a message for async broadcast to all students.
     * Non-blocking (offer) — safe to call from the JavaFX Application Thread.
     * Releases the dispatch semaphore so the dispatch thread wakes immediately.
     */
    public void broadcast(Message msg) {
        if (!running) return;
        switch (msg.getType()) {
            case WHITEBOARD_STROKE, ANNOTATION_STROKE, WHITEBOARD_CLEAR, ANNOTATION_CLEAR, FULL_STATE, UNDO, REDO ->
                latestProgressMap.remove("STROKE_PROGRESS_" + msg.getSenderName());
            default -> { }
        }
        if (dispatchQueue.offer(() -> doSendAll(msg))) dispatchSignal.release();
        else System.err.println("[TeacherServer] Dispatch queue full: " + msg.getType());
    }

    /**
     * Enqueues a FILE_SHARE_START, FILE_CHUNK, or FILE_SHARE_COMPLETE message into
     * the low-priority file chunk queue. BLOCKS the calling thread if the queue is
     * full (capacity = MAX_FILE_CHUNK_QUEUE). This provides backpressure so file
     * sender threads pause disk reads rather than flooding heap with pending chunks.
     *
     * Must NOT be called from the FX thread — only from file sender background threads.
     *
     * @throws InterruptedException if the sender thread is interrupted while waiting.
     */
    public void broadcastFileChunk(Message msg) throws InterruptedException {
        fileChunkQueue.put(msg); // blocks when queue is full
        dispatchSignal.release();
    }

    /**
     * Enqueues a message using a latest-value pattern.
     * If a pending message with the same key already exists, it is atomically replaced.
     * Non-blocking — safe to call from the JavaFX Application Thread.
     * Releases the dispatch semaphore so the dispatch thread wakes immediately.
     *
     * @param key A string key identifying the slot (e.g. "STROKE_PROGRESS_Teacher").
     * @param msg The message to send.
     */
    public void broadcastLatest(String key, Message msg) {
        if (!running) return;
        latestProgressMap.put(key, msg);
        dispatchSignal.release();
    }

    /**
     * Adds a new ClientHandler after successful authentication.
     * Sends a full-state snapshot ONLY to this new client, then broadcasts the updated student list.
     */
    public void addClient(ClientHandler handler) {
        // Capture every tab on the FX thread, then enqueue registration between the
        // preceding and following edits. A late join must not replay an edit twice.
        Platform.runLater(() -> {
            if (!running || !handler.isActive()) return;
            List<Message> initial = new ArrayList<>();
            try {
                collect(initial, stateSupplier);
                collect(initial, pptStateSupplier);
                collect(initial, pptWhiteboardStateSupplier);
                collect(initial, codeStateSupplier);
                collect(initial, tabStateSupplier);
            } catch (RuntimeException ex) {
                System.err.println("[TeacherServer] Session snapshot failed: " + ex.getMessage());
                handler.shutdown();
                return;
            }
            boolean queued = dispatchQueue.offer(() -> {
                synchronized (clients) {
                    if (!running || !handler.isActive()) return;
                    for (Message msg : initial) {
                        if (!handler.enqueue(msg)) { handler.shutdown(); return; }
                    }
                    clients.add(handler);
                }
                broadcastStudentList();
                Platform.runLater(onClientListChanged);
            });
            if (queued) dispatchSignal.release();
            else handler.shutdown();
        });
    }

    private static void collect(List<Message> messages, Supplier<Message> supplier) {
        if (supplier == null) return;
        Message message = supplier.get();
        if (message != null) messages.add(message);
    }

    /**
     * Removes a ClientHandler on disconnect,
     * then broadcasts the updated student list and notifies the UI.
     */
    public void removeClient(ClientHandler handler) {
        sessions.remove(handler);
        if (!clients.remove(handler) || !running) return;
        broadcastStudentList();
        Platform.runLater(onClientListChanged);
    }

    /**
     * Builds the current list of student names and broadcasts it as STUDENT_LIST_UPDATE.
     */
    public void broadcastStudentList() {
        List<String> names = getConnectedNames();
        broadcast(new Message(MessageType.STUDENT_LIST_UPDATE, names, "Teacher"));
    }

    /**
     * Returns a snapshot of connected student names for UI display.
     */
    public List<String> getConnectedNames() {
        List<String> names = new ArrayList<>();
        synchronized (clients) {
            for (ClientHandler c : clients) {
                names.add(c.getStudentName());
            }
        }
        return names;
    }

    /** Returns the port this server is listening on. */
    public int getPort() { return serverSocket == null ? port : serverSocket.getLocalPort(); }
}
