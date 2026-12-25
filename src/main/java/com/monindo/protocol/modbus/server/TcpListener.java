package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.DecodeException;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.serial.SocketSerialChannel;
import com.monindo.protocol.modbus.tls.ModbusTls;
import com.monindo.protocol.modbus.transport.CertificateRole;
import com.monindo.protocol.modbus.transport.AnomalyReports;
import com.monindo.protocol.modbus.transport.Events;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.net.ssl.SSLSocket;

/** Accepts connections and serves each on its own virtual thread. */
final class TcpListener implements AutoCloseable {

    /** The settings of the listener. */
    record Settings(InetSocketAddress address, ModbusTls tls, SerialMode framing, ConnectionPolicy connections,
            int maxConnections, int maxPerPeer, boolean evictIdle, Duration idleTimeout, Duration receiveTimeout,
            Duration writeTimeout, Duration frameSilence, Duration asciiGap, int maxConcurrentRequests, int maxRequestsPerSecond, Set<UnitId> units,
            boolean anyProtocolId) {
    }

    private final Settings settings;
    private final Processor processor;
    private final Events events;
    private final ScheduledExecutorService scheduler;
    private final Semaphore working;
    private final Set<Session> sessions = new HashSet<>();
    private final Diagnostics diagnostics = new Diagnostics();
    private final ServerSocket server;
    private volatile boolean running;

    private static final class Session {
        private final Socket socket;
        private final InetAddress peer;
        private volatile long lastActivity = System.nanoTime();
        private volatile boolean busy;
        private Thread thread;

        Session(Socket socket) {
            this.socket = socket;
            this.peer = socket.getInetAddress();
        }
    }

    private TcpListener(ServerSocket server, Settings settings, Processor processor, Events events,
            ScheduledExecutorService scheduler) {
        this.server = server;
        this.settings = settings;
        this.processor = processor;
        this.events = events;
        this.scheduler = scheduler;
        this.working = new Semaphore(settings.maxConcurrentRequests());
    }

    /** Binds the port and starts to accept. */
    static TcpListener open(Settings settings, Processor processor, Events events,
            ScheduledExecutorService scheduler) throws IOException {
        ServerSocket socket = new ServerSocket();
        try {
            socket.setReuseAddress(true);
            socket.bind(settings.address());
        } catch (IOException e) {
            socket.close();
            throw e;
        }
        TcpListener listener = new TcpListener(socket, settings, processor, events, scheduler);
        listener.running = true;
        Thread.ofVirtual().name("modbus-server-accept").start(listener::accept);
        return listener;
    }

    int port() {
        return server.getLocalPort();
    }

    private void accept() {
        while (running) {
            try {
                admit(server.accept());
            } catch (IOException e) {
                if (running) {
                    events.emit(DiagnosticEvent.Type.CONNECTION_REJECTED, "", "accept failed");
                    // Do not spin if the process has no free file descriptor.
                    java.util.concurrent.locks.LockSupport.parkNanos(100_000_000);
                }
            }
        }
    }

    private void admit(Socket socket) {
        Session session = new Session(socket);
        String name = session.peer.getHostAddress();
        String refusal = null;
        Session evicted = null;
        synchronized (sessions) {
            if (!running) {
                refusal = "the server closes";
            } else if (!accepted(session.peer)) {
                refusal = "not permitted by the connection policy [refused by policy. The builder method .connections(...) decides]";
            } else {
                boolean full = sessions.size() >= settings.maxConnections();
                Session idle = full && settings.evictIdle()
                        ? sessions.stream().filter(s -> !s.busy)
                                .min((a, b) -> Long.signum(a.lastActivity - b.lastActivity)).orElse(null)
                        : null;
                Session leaving = idle;
                if (full && idle == null) {
                    refusal = "too many connections [refused by a limit. Set it with .maxConnections(...) on the builder]";
                } else if (sessions.stream().filter(s -> s != leaving && s.peer.equals(session.peer))
                        .count() >= settings.maxPerPeer()) {
                    refusal = "too many connections of this peer [refused by a limit. Set it with .maxConnections(...) on the builder]";
                } else if (full) {
                    evicted = idle;
                    sessions.remove(idle);
                }
            }
            if (refusal == null) {
                sessions.add(session);
                session.thread = Thread.ofVirtual().name("modbus-server-session").unstarted(() -> serve(session));
            }
        }
        if (evicted != null) {
            events.emit(DiagnosticEvent.Type.CONNECTION_REJECTED, evicted.peer.getHostAddress(),
                    "oldest idle connection closed at the connection limit [refused by a limit. Set it with .maxConnections(...) and .closeIdleAtLimit(...) on the builder]");
            closeQuietly(evicted.socket);
        }
        if (refusal != null) {
            events.emit(DiagnosticEvent.Type.CONNECTION_REJECTED, name, refusal);
            closeQuietly(socket);
            return;
        }
        session.thread.start();
    }

    private boolean accepted(InetAddress peer) {
        try {
            return settings.connections().accepts(peer);
        } catch (RuntimeException e) {
            events.emit(DiagnosticEvent.Type.MODEL_FAILURE, peer.getHostAddress(), "connection policy failed");
            return false;
        }
    }

    private void serve(Session session) {
        String name = session.peer.getHostAddress();
        Socket socket = session.socket;
        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            Optional<String> role = Optional.empty();
            if (settings.tls() != null) {
                SSLSocket secure = handshake(session);
                if (secure == null) {
                    return;
                }
                socket = secure;
                role = CertificateRole.of(secure.getSession());
            }
            events.emit(DiagnosticEvent.Type.CONNECTED, name, "connection open");
            if (settings.framing() == null) {
                serveMbap(session, socket, role);
            } else {
                serveSerialFrames(session, socket);
            }
        } catch (IOException e) {
            events.emit(DiagnosticEvent.Type.DISCONNECTED, name, e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            events.emit(DiagnosticEvent.Type.MODEL_FAILURE, name, "session failed: " + e.getClass().getName());
        } finally {
            closeQuietly(socket);
            synchronized (sessions) {
                sessions.remove(session);
            }
        }
    }

    private SSLSocket handshake(Session session) throws IOException {
        ScheduledFuture<?> watchdog = watchdog(session.socket, settings.receiveTimeout());
        try {
            if (!(settings.tls().context().getSocketFactory()
                    .createSocket(session.socket, null, session.socket.getPort(), true) instanceof SSLSocket secure)) {
                throw new IOException("the TLS provider gave no TLS socket");
            }
            secure.setUseClientMode(false);
            secure.setSSLParameters(settings.tls().parameters(false));
            secure.startHandshake();
            return secure;
        } catch (IOException e) {
            events.emit(DiagnosticEvent.Type.TLS_HANDSHAKE_FAILED, session.peer.getHostAddress(),
                    e.getClass().getSimpleName());
            return null;
        } finally {
            watchdog.cancel(false);
        }
    }

    private void serveMbap(Session session, Socket socket, Optional<String> role) throws IOException {
        String name = session.peer.getHostAddress();
        Processor.Source source = new Processor.Source(Optional.of(session.peer), name, role, diagnostics,
                delimiter -> {
                    throw new IllegalArgumentException("no ASCII line");
                }, settings.tls() == null ? "tcp" : "tls");
        MbapStream stream = new MbapStream(socket, settings.idleTimeout(), settings.receiveTimeout());
        OutputStream out = socket.getOutputStream();
        Rate rate = new Rate();
        try {
            for (Mbap.Frame frame = stream.next(); frame != null && running; frame = stream.next()) {
                if (frame.header().protocolId() != Mbap.PROTOCOL_ID) {
                    if (!settings.anyProtocolId()) {
                        Mbap.Frame refused = frame;
                        events.anomaly(DiagnosticEvent.Type.MALFORMED_FRAME, frame.header().unitId(), name,
                                "protocol id is not 0: request discarded", ServerTolerance.PROTOCOL_ID,
                                () -> Processor.evidence(source, AnomalyReports.Stage.MBAP, refused.header().unitId(),
                                        null, List.of(), AnomalyReports.received(refused)));
                        continue;
                    }
                    events.tolerated(frame.header().unitId(), name, "protocol id is not 0",
                            ServerTolerance.PROTOCOL_ID);
                }
                byte[] pdu = frame.pdu().toByteArray();
                UnitId unit = frame.header().unitId();
                int transaction = frame.header().transactionId();
                exchange(session, rate, unit, pdu, () -> {
                    if (!settings.units().isEmpty() && !settings.units().contains(unit)) {
                        events.exception(unit, ExceptionCode.GATEWAY_TARGET_DEVICE_FAILED_TO_RESPOND.value());
                        return refusal(pdu, ExceptionCode.GATEWAY_TARGET_DEVICE_FAILED_TO_RESPOND);
                    }
                    return processor.handle(source, unit, pdu, false);
                }, response -> {
                    if (response.length > 0) {
                        out.write(Mbap.encode(transaction, unit, response));
                        out.flush();
                    }
                });
            }
        } catch (DecodeException e) {
            // A length that cannot be: the stream is out of step and the session ends.
            events.anomaly(DiagnosticEvent.Type.MALFORMED_FRAME, null, name, e.getMessage(), null,
                    () -> Processor.evidence(source, AnomalyReports.Stage.MBAP, new UnitId(stream.header()[6] & 0xFF),
                            e.reason(), List.of(), new AnomalyReports.Frame(true, true, stream.header())));
            return;
        }
        events.emit(DiagnosticEvent.Type.DISCONNECTED, name, "connection closed");
    }

    /** The requests of one connection in the current second. */
    private static final class Rate {
        private long windowStart = System.nanoTime();
        private int inWindow;

        boolean allows(long now, int limit) {
            if (now - windowStart >= 1_000_000_000L) {
                windowStart = now;
                inWindow = 0;
            }
            return ++inWindow <= limit;
        }
    }

    /**
     * Serves one request of a session within its limits, for both framings: the rate, the number of requests at the
     * same time and the time to write the answer. The session is busy, and was active now.
     */
    private void exchange(Session session, Rate rate, UnitId unit, byte[] pdu, Supplier<byte[]> handle,
            SerialSession.Reply reply) throws IOException {
        String name = session.peer.getHostAddress();
        long now = System.nanoTime();
        session.lastActivity = now;
        session.busy = true;
        try {
            byte[] response;
            if (!rate.allows(now, settings.maxRequestsPerSecond())) {
                events.emit(DiagnosticEvent.Type.RATE_LIMITED, unit, name,
                        "too many requests per second [refused by a limit. Set it with .maxRequestsPerSecond(...) on the builder]");
                response = refusal(pdu, ExceptionCode.SERVER_DEVICE_BUSY);
            } else if (!working.tryAcquire()) {
                events.emit(DiagnosticEvent.Type.OVERLOAD, unit, name,
                        "too many requests at the same time [refused by a limit. Set it with .maxConcurrentRequests(...) on the builder]");
                response = refusal(pdu, ExceptionCode.SERVER_DEVICE_BUSY);
            } else {
                try {
                    response = handle.get();
                } finally {
                    working.release();
                }
            }
            ScheduledFuture<?> watchdog = watchdog(session.socket, settings.writeTimeout());
            try {
                reply.send(response);
            } finally {
                watchdog.cancel(false);
            }
        } finally {
            session.busy = false;
        }
    }

    private static byte[] refusal(byte[] pdu, ExceptionCode code) {
        return new byte[] {(byte) (pdu[0] | 0x80), (byte) code.value()};
    }

    private void serveSerialFrames(Session session, Socket socket) throws IOException {
        SerialSettings line = SerialSettings.DEFAULT;
        try (SocketSerialChannel channel = SocketSerialChannel.over(socket)) {
            channel.open(line);
            Rate rate = new Rate();
            new SerialSession(channel, settings.framing(), line, settings.frameSilence(), settings.asciiGap(),
                    settings.units(), processor, diagnostics, Optional.of(session.peer), events,
                    (unit, pdu, handle, reply) -> exchange(session, rate, unit, pdu, handle, reply))
                    .run(() -> running, settings.idleTimeout());
        }
    }

    private ScheduledFuture<?> watchdog(Socket socket, Duration limit) {
        return scheduler.schedule(() -> closeQuietly(socket), limit.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        running = false;
        List<Session> open;
        synchronized (sessions) {
            open = new ArrayList<>(sessions);
        }
        try {
            server.close();
        } catch (IOException e) {
            System.getLogger(TcpListener.class.getName()).log(System.Logger.Level.DEBUG, "close failed", e);
        }
        for (Session session : open) {
            closeQuietly(session.socket);
        }
    }

    int connections() {
        synchronized (sessions) {
            return sessions.size();
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException e) {
            System.getLogger(TcpListener.class.getName()).log(System.Logger.Level.DEBUG, "close failed", e);
        }
    }
}
