package com.classroom.client;

import com.classroom.model.Message;
import com.classroom.model.MessageType;
import com.classroom.util.NetworkUtil;
import javafx.application.Platform;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.function.Consumer;

public class StudentClient {

    private final String host;
    private final int port;
    private final String studentName;
    private Socket socket;
    private ObjectOutputStream out;
    private ObjectInputStream in;
    private volatile boolean running;
    // Limit large file buffers awaiting the JavaFX event loop.
    private final java.util.concurrent.Semaphore fileSlots = new java.util.concurrent.Semaphore(16);
    private Runnable onDisconnectCallback; // called on FX thread when server drops unexpectedly
    private final Consumer<Message> onMessageReceived; // UI callback

    public StudentClient(String host, int port, String studentName,
                         Consumer<Message> onMessageReceived) {
        this.host = host;
        this.port = port;
        this.studentName = studentName;
        this.onMessageReceived = onMessageReceived;
    }

    /**
     * Opens a TCP socket to host:port, performs the AUTH handshake, and
     * starts the background listener thread.
     * Throws IOException if the connection or authentication fails.
     */
    public void connect() throws Exception {
        connect(null);
    }

    /** Queue the UI setup first, before the listener can deliver a snapshot. */
    public void connect(Runnable onReady) throws IOException {
        socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), 5000);
            socket.setSoTimeout(5000);
            out = NetworkUtil.createOutputStream(socket);
            in = NetworkUtil.createInputStream(socket);
            if (!NetworkUtil.sendMessage(out, new Message(MessageType.AUTH_REQUEST, null, studentName))) {
                throw new IOException("Unable to send join request.");
            }
            Message response = NetworkUtil.readMessage(in);
            if (response == null || response.getType() != MessageType.AUTH_SUCCESS) {
                throw new IOException("The teacher did not accept the join request.");
            }
            socket.setSoTimeout(0);
            running = true;
            if (onReady != null) Platform.runLater(onReady);
            startListenerThread();
        } catch (IOException | RuntimeException ex) {
            running = false;
            closeStreams();
            throw ex;
        }
    }

    /**
     * Daemon thread that reads Messages from the server and forwards them
     * to the UI callback via Platform.runLater.
     */
    private void startListenerThread() {
        Thread listener = new Thread(() -> {
            while (running) {
                Message msg = NetworkUtil.readMessage(in);
                if (msg == null) {
                    boolean notify = running;
                    running = false;
                    closeStreams();
                    if (notify) Platform.runLater(() -> {
                        if (onDisconnectCallback != null) onDisconnectCallback.run();
                    });
                    break;
                }
                if (msg.getType() == MessageType.DISCONNECT) {
                    running = false;
                    closeStreams();
                }
                if (msg.getType() == MessageType.FILE_CHUNK) {
                    fileSlots.acquireUninterruptibly();
                    Platform.runLater(() -> {
                        try { onMessageReceived.accept(msg); }
                        finally { fileSlots.release(); }
                    });
                } else {
                    Platform.runLater(() -> onMessageReceived.accept(msg));
                }
            }
        });
        listener.setDaemon(true);
        listener.start();
    }

    /**
     * Gracefully disconnects: sends DISCONNECT, then closes all streams.
     */
    public void disconnect() {
        if (!running) return;
        running = false;
        if (isConnected()) {
            NetworkUtil.sendMessage(out,
                    new Message(MessageType.DISCONNECT, null, studentName));
        }
        closeStreams();
        System.out.println("[StudentClient] Disconnected.");
    }

    public String getStudentName() { return studentName; }
    public String getSessionAddress() { return host + ":" + port; }

    /** Returns true if the socket is open and connected. */
    public boolean isConnected() {
        return socket != null && socket.isConnected() && !socket.isClosed();
    }

    /**
     * Registers a callback to be invoked on the JavaFX Application Thread
     * when the server connection is lost unexpectedly (not a graceful disconnect).
     * Must be called before the listener thread delivers the disconnect.
     */
    public void setOnDisconnect(Runnable callback) {
        this.onDisconnectCallback = callback;
    }

    private void closeStreams() {
        // Closing the socket also wakes a blocked reader and releases both streams.
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) { }
    }
}
