package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.DiagnosticListener;
import com.monindo.protocol.modbus.Statistics;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.tls.ModbusTls;
import com.monindo.protocol.modbus.transport.Events;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * A Modbus server (slave): it serves the data of the application to Modbus clients over TCP, Modbus/TCP Security
 * (TLS) or a serial line. The application gives the data as a {@link ModbusDataModel}.
 *
 * {@snippet class=JavadocSnippetsTest region=quick-start}
 *
 * <h2 id="defaults">Closed by default</h2>
 * <ul>
 *   <li>There is no default bind address: the application chooses the network interface.</li>
 *   <li>A TCP server accepts no connection until {@link Builder#connections(ConnectionPolicy)} permits it.</li>
 *   <li>No server does a write until {@link Builder#writes(RequestPolicy)} permits it. A refused request gets
 *       exception 01 (illegal function).</li>
 *   <li>No server does a diagnostics function that changes the device until
 *       {@link Builder#diagnosticControl(RequestPolicy)} permits it.</li>
 *   <li>Each limit is on: connections, requests at the same time, requests in a second, and time limits.</li>
 * </ul>
 *
 * <h2 id="lifecycle">Lifecycle</h2>
 * <ol>
 *   <li>Choose the line with {@link #tcp(InetAddress, ModbusDataModel)},
 *       {@link #tcp(InetSocketAddress, ModbusDataModel)} or
 *       {@link #serial(Supplier, SerialMode, SerialSettings, UnitId, ModbusDataModel) serial}. Set the
 *       {@link Builder}, then call {@link Builder#build()}. The server opens nothing yet.</li>
 *   <li>Call {@link #start()}. The server opens the port or the line, and serves.</li>
 *   <li>Call {@link #close()}. The server closes the port or the line and all connections. It cannot start
 *       again.</li>
 * </ol>
 *
 * <h2 id="checks">Checks</h2>
 * The server checks each request in this order, and stops at the first refusal: the connection policy and limits,
 * TLS, the header, the rate, the unit, the number of requests at the same time, the format and the values of the
 * request, the listen only mode, the request policy, and last the data model. A serial line function that the
 * server does not serve gets exception 01, also when its data is wrong. The same applies to a diagnostics
 * sub-function that the server does not have.
 *
 * <table class="striped">
 *   <caption>Policies</caption>
 *   <thead>
 *     <tr><th scope="col">Builder method</th><th scope="col">Default</th><th scope="col">Decides on</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><th scope="row">{@link Builder#connections(ConnectionPolicy) connections}</th><td>nobody</td>
 *         <td>the clients that can connect over TCP</td></tr>
 *     <tr><th scope="row">{@link Builder#reads(RequestPolicy) reads}</th><td>all</td>
 *         <td>the functions that change nothing</td></tr>
 *     <tr><th scope="row">{@link Builder#writes(RequestPolicy) writes}</th><td>nothing</td>
 *         <td>functions 05, 06, 15, 16, 21, 22 and 23; function 23 also needs the read policy</td></tr>
 *     <tr><th scope="row">{@link Builder#diagnosticControl(RequestPolicy) diagnosticControl}</th><td>nothing</td>
 *         <td>the diagnostics functions that change the device: restart, listen only, clear counters, ASCII
 *         delimiter</td></tr>
 *   </tbody>
 * </table>
 *
 * <h2 id="threads">Threads</h2>
 * Each TCP connection has its own virtual thread. A serial line has one platform thread, because a serial channel can
 * block in native code. The server calls the data model and the policies on these threads, so several connections can call them at the same time: they must be thread-safe.
 * Keep each call short: a slow call delays the next requests of its connection. The class itself is thread-safe.
 *
 * <h2 id="serial">Serial line</h2>
 * A slave answers only its own addresses. It does a broadcast request that the policies permit, but never answers
 * it. It never answers a frame with a bad check. Other slaves can share the line: the server does not use their
 * requests and their responses as requests, and counts them only as messages on the bus. In the listen only mode,
 * the server sends nothing, also no exception response, until a restart request that the policy permits. On a
 * serial line, the server also serves functions 07, 08, 11, 12 and 17 by default: see
 * {@link Builder#serialLineFunctions(boolean)}.
 *
 * @spec https://www.modbus.org/file/secure/modbusprotocolspecification.pdf
 *       MODBUS Application Protocol Specification V1.1b3
 * @spec https://www.modbus.org/file/secure/messagingimplementationguide.pdf
 *       MODBUS Messaging on TCP/IP Implementation Guide V1.0b
 * @spec https://www.modbus.org/file/secure/modbusoverserial.pdf
 *       MODBUS over Serial Line Specification and Implementation Guide V1.02
 * @spec https://www.modbus.org/file/secure/modbussecurityprotocol.pdf
 *       MODBUS/TCP Security Protocol Specification v36
 */
public final class ModbusServer implements AutoCloseable {

    private enum State { NEW, RUNNING, CLOSED }

    private final Builder settings;
    private final Events events;
    private final Processor processor;
    /** A lock and not a monitor: a virtual thread that waits here must not hold its carrier. */
    private final ReentrantLock lock = new ReentrantLock();
    private State state = State.NEW;
    private volatile boolean running;
    private TcpListener listener;
    private ScheduledThreadPoolExecutor scheduler;
    private Thread serialThread;
    private volatile SerialChannel serialChannel;

    private ModbusServer(Builder builder) {
        this.settings = new Builder(builder);
        this.events = new Events(builder.listener);
        if (builder.anomalyReports) {
            events.anomalyReports("server", builder.tolerances, ModbusServer.class);
        }
        boolean serialFrames = builder.channels != null || builder.framing != null;
        this.processor = new Processor(builder.model, builder.reads, builder.writes, builder.diagnosticControl,
                builder.serialFunctions.orElse(serialFrames), Set.copyOf(builder.tolerances), events);
    }

    /**
     * Starts a Modbus TCP server on a chosen address and port. Plain Modbus TCP has no authentication and no
     * encryption: set {@link Builder#tls(ModbusTls)} for Modbus/TCP Security.
     *
     * @param address the local address and port to bind; the usual port is 502, or 802 with TLS. Port 0 takes a free
     *                port, which {@link #port()} gives after {@link #start()}
     * @param model   the data of the application
     * @return a new builder
     */
    public static Builder tcp(InetSocketAddress address, ModbusDataModel model) {
        Builder b = new Builder();
        b.address = Objects.requireNonNull(address, "address");
        b.model = Objects.requireNonNull(model, "model");
        return b;
    }

    /**
     * Starts a Modbus TCP server on the usual port: 502, or 802 once {@link Builder#tls(ModbusTls)} is set. Some
     * systems permit ports below 1024 only to privileged users.
     *
     * @param bindAddress the local address to bind; there is no default
     * @param model       the data of the application
     * @return a new builder
     */
    public static Builder tcp(InetAddress bindAddress, ModbusDataModel model) {
        Builder b = tcp(new InetSocketAddress(Objects.requireNonNull(bindAddress, "bindAddress"), 502), model);
        b.usualPort = true;
        return b;
    }

    /**
     * Starts a slave on a serial line, or on a channel that carries serial frames.
     *
     * {@snippet class=JavadocSnippetsTest region=serial}
     *
     * @param channels the source of channels; the server asks it for a new channel when the line failed
     * @param mode     RTU or ASCII, as the other devices of the line use
     * @param settings the line settings of the line
     * @param unit     the slave address, 1 to 247; {@link Builder#units(UnitId...)} can replace it with several
     * @param model    the data of the application
     * @return a new builder
     * @throws IllegalArgumentException if the unit is not a slave address 1 to 247, or if the mode is RTU and the
     *                                  settings have 7 data bits
     */
    public static Builder serial(Supplier<? extends SerialChannel> channels, SerialMode mode,
            SerialSettings settings, UnitId unit, ModbusDataModel model) {
        if (!unit.isSerialSlave()) {
            throw new IllegalArgumentException("slave address out of range 1-247: " + unit.value());
        }
        Builder b = new Builder();
        b.channels = Objects.requireNonNull(channels, "channels");
        b.mode = Objects.requireNonNull(mode, "mode");
        b.line = Objects.requireNonNull(settings, "settings");
        if (mode == SerialMode.RTU && settings.dataBits() != 8) {
            throw new IllegalArgumentException("RTU needs 8 data bits, not " + settings.dataBits()
                    + ": a frame uses all the bits of a byte");
        }
        b.units.add(unit);
        b.model = Objects.requireNonNull(model, "model");
        return b;
    }

    /**
     * Opens the port or the line and starts to serve. It returns when the port or the line is open.
     *
     * @throws IOException           if the port or the line cannot be opened, for example because another program
     *                               uses the port
     * @throws IllegalStateException if the server was started or closed before
     */
    public void start() throws IOException {
        lock.lock();
        try {
            if (state != State.NEW) {
                throw new IllegalStateException("the server is " + state);
            }
            if (settings.channels == null) {
                scheduler = new ScheduledThreadPoolExecutor(1,
                        Thread.ofPlatform().daemon().name("modbus-server-timer").factory());
                scheduler.setRemoveOnCancelPolicy(true);
                try {
                    listener = TcpListener.open(new TcpListener.Settings(settings.address, settings.tls, settings.framing,
                        settings.connections, settings.maxConnections, settings.maxPerPeer, settings.evictIdle,
                        settings.idleTimeout, settings.receiveTimeout, settings.writeTimeout, settings.frameSilence,
                        settings.asciiGap,
                        settings.maxConcurrentRequests, settings.maxRequestsPerSecond, Set.copyOf(settings.units),
                        settings.tolerances.contains(ServerTolerance.PROTOCOL_ID)),
                        processor, events, scheduler);
                } catch (IOException e) {
                    scheduler.shutdownNow();
                    throw e;
                }
                running = true;
            } else {
                startLine();
            }
            state = State.RUNNING;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Gives the local TCP port. Use it after a bind to port 0.
     *
     * @return the port that the server listens on
     * @throws IllegalStateException if the server does not run, or serves a serial line
     */
    public int port() {
        lock.lock();
        try {
            if (state != State.RUNNING || listener == null) {
                throw new IllegalStateException("no TCP port");
            }
            return listener.port();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Gives the number of open TCP connections.
     *
     * @return the number, 0 before {@link #start()} and for a serial line
     */
    public int connections() {
        lock.lock();
        try {
            return listener == null ? 0 : listener.connections();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Gives the counters of this server: requests, answers, exception codes and events, for all units
     * and for each one.
     *
     * @return a copy of the counters now
     */
    public Statistics statistics() {
        return events.statistics();
    }

    /**
     * Opens the line on its own thread and waits for the result. A channel can block in native code, and the caller can
     * be a virtual thread.
     */
    private void startLine() throws IOException {
        CompletableFuture<Void> opened = new CompletableFuture<>();
        running = true;
        serialThread = Thread.ofPlatform().daemon().name("modbus-server-serial").start(() -> {
            SerialChannel channel;
            try {
                channel = openLine();
            } catch (Throwable e) {
                // Also an Error, such as a native library that does not load: the caller waits for the result.
                opened.completeExceptionally(e);
                return;
            }
            opened.complete(null);
            serveLine(channel);
        });
        try {
            opened.get();
        } catch (InterruptedException e) {
            running = false;
            serialThread.interrupt();
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (ExecutionException e) {
            running = false;
            serialThread = null;
            if (e.getCause() instanceof IOException refused) {
                throw refused;
            }
            throw new IOException("the line did not open", e.getCause());
        }
    }

    /** Ends a read that waits. A virtual thread hands this to a platform thread, because the close can block. */
    private void closeLine() throws InterruptedException {
        SerialChannel channel = serialChannel;
        if (channel == null) {
            return;
        }
        if (Thread.currentThread().isVirtual()) {
            Thread.ofPlatform().daemon().name("modbus-server-serial-close").start(() -> closeQuietly(channel)).join();
        } else {
            closeQuietly(channel);
        }
    }

    private SerialChannel openLine() throws IOException {
        SerialChannel channel = settings.channels.get();
        try {
            channel.open(settings.line);
        } catch (IOException | RuntimeException e) {
            closeQuietly(channel);
            throw e;
        }
        serialChannel = channel;
        return channel;
    }

    private void serveLine(SerialChannel first) {
        Diagnostics diagnostics = new Diagnostics();
        SerialChannel channel = first;
        while (running) {
            try {
                if (channel == null) {
                    channel = openLine();
                    events.emit(DiagnosticEvent.Type.RECONNECTED, "serial", "line open again");
                }
                new SerialSession(channel, settings.mode, settings.line, settings.frameSilence, settings.asciiGap,
                        Set.copyOf(settings.units), processor, diagnostics, Optional.empty(), events,
                        SerialSession.Admission.NONE)
                        .run(() -> running, Duration.ZERO);
            } catch (IOException | RuntimeException e) {
                if (running) {
                    events.emit(DiagnosticEvent.Type.DISCONNECTED, "serial", "line failed");
                    if (channel != null) {
                        closeQuietly(channel);
                        channel = null;
                    }
                    LockSupport.parkNanos(settings.reopenDelay.toNanos());
                }
            }
        }
        if (channel != null) {
            closeQuietly(channel);
        }
    }

    /**
     * Closes the port or the line and all connections. The server cannot start again. A second call does nothing.
     */
    @Override
    public void close() {
        lock.lock();
        try {
            if (state == State.CLOSED) {
                return;
            }
            state = State.CLOSED;
            running = false;
            if (listener != null) {
                listener.close();
            }
            if (scheduler != null) {
                scheduler.shutdownNow();
            }
            if (serialThread != null) {
                serialThread.interrupt();
                try {
                    closeLine();
                    serialThread.join(Duration.ofSeconds(2));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            events.close();
        } finally {
            lock.unlock();
        }
    }

    private static void closeQuietly(SerialChannel channel) {
        try {
            channel.close();
        } catch (IOException e) {
            System.getLogger(ModbusServer.class.getName()).log(System.Logger.Level.DEBUG, "close failed", e);
        }
    }

    /**
     * The settings of a server. Each setting has a default; the defaults are closed, as
     * {@linkplain ModbusServer##defaults Closed by default} says. A value out of range causes an
     * {@link IllegalArgumentException} at once. A builder is not thread-safe.
     */
    public static final class Builder {

        private InetSocketAddress address;
        private boolean usualPort;
        private ModbusTls tls;
        private SerialMode framing;
        private Supplier<? extends SerialChannel> channels;
        private SerialMode mode;
        private SerialSettings line;
        private ModbusDataModel model;
        private final Set<UnitId> units = new LinkedHashSet<>();
        private ConnectionPolicy connections = ConnectionPolicy.denyAll();
        private RequestPolicy reads = RequestPolicy.allowAll();
        private RequestPolicy writes = RequestPolicy.denyAll();
        private RequestPolicy diagnosticControl = RequestPolicy.denyAll();
        private Optional<Boolean> serialFunctions = Optional.empty();
        private int maxConnections = 32;
        private int maxPerPeer = 8;
        private boolean evictIdle = true;
        private int maxConcurrentRequests = 16;
        private int maxRequestsPerSecond = 1000;
        private Duration idleTimeout = Duration.ofMinutes(10);
        private Duration receiveTimeout = Duration.ofSeconds(10);
        private Duration writeTimeout = Duration.ofSeconds(10);
        private Duration frameSilence = Duration.ofMillis(50);
        private Duration asciiGap = Duration.ofSeconds(1);
        private Duration reopenDelay = Duration.ofSeconds(1);
        private final Set<ServerTolerance> tolerances = EnumSet.noneOf(ServerTolerance.class);
        private boolean anomalyReports;
        private DiagnosticListener listener;

        private Builder() {
        }

        private Builder(Builder b) {
            address = b.address;
            usualPort = b.usualPort;
            tls = b.tls;
            framing = b.framing;
            channels = b.channels;
            mode = b.mode;
            line = b.line;
            model = b.model;
            units.addAll(b.units);
            connections = b.connections;
            reads = b.reads;
            writes = b.writes;
            diagnosticControl = b.diagnosticControl;
            serialFunctions = b.serialFunctions;
            maxConnections = b.maxConnections;
            maxPerPeer = b.maxPerPeer;
            evictIdle = b.evictIdle;
            maxConcurrentRequests = b.maxConcurrentRequests;
            maxRequestsPerSecond = b.maxRequestsPerSecond;
            idleTimeout = b.idleTimeout;
            receiveTimeout = b.receiveTimeout;
            writeTimeout = b.writeTimeout;
            frameSilence = b.frameSilence;
            asciiGap = b.asciiGap;
            reopenDelay = b.reopenDelay;
            tolerances.addAll(b.tolerances);
            anomalyReports = b.anomalyReports;
            listener = b.listener;
        }

        /**
         * Uses Modbus/TCP Security: each client needs a certificate that the trust of the settings accepts. The role
         * in the client certificate goes to the policies, in {@link RequestContext#role()}. With
         * {@link ModbusServer#tcp(InetAddress, ModbusDataModel)}, the port becomes 802.
         *
         * {@snippet class=JavadocSnippetsTest region=tls}
         *
         * @param settings the TLS settings
         * @return this builder
         * @throws IllegalStateException if the builder is for a serial line or for serial frames over TCP
         */
        public Builder tls(ModbusTls settings) {
            tcpOnly();
            if (framing != null) {
                throw new IllegalStateException("TLS applies to Modbus TCP only");
            }
            this.tls = Objects.requireNonNull(settings, "settings");
            if (usualPort) {
                this.address = new InetSocketAddress(address.getAddress(), 802);
            }
            return this;
        }

        /**
         * Serves RTU or ASCII frames on the TCP port instead of Modbus TCP, as a serial gateway does. It needs
         * {@link #units(UnitId...)} with slave addresses. There is no TLS in this form.
         *
         * @param mode RTU or ASCII
         * @return this builder
         * @throws IllegalStateException if the builder is for a serial line, or if TLS is set
         */
        public Builder serialFramesOverTcp(SerialMode mode) {
            tcpOnly();
            if (tls != null) {
                throw new IllegalStateException("TLS applies to Modbus TCP only");
            }
            this.framing = Objects.requireNonNull(mode, "mode");
            return this;
        }

        /**
         * Answers only for these units, and replaces the units set before. By default, a TCP server answers for each
         * unit identifier, and a serial slave for the address given to {@code serial}: on a serial line, include
         * that address in the list. Once this is set, a TCP server answers exception 0B (gateway target device failed
         * to respond) for another unit.
         *
         * @param accepted the units
         * @return this builder
         * @throws IllegalArgumentException if the builder is for a serial line and a unit is not a slave address 1 to
         *                                  247
         */
        public Builder units(UnitId... accepted) {
            if (channels != null) {
                for (UnitId unit : accepted) {
                    if (!unit.isSerialSlave()) {
                        throw new IllegalArgumentException("slave address out of range 1-247: " + unit.value());
                    }
                }
            }
            units.clear();
            units.addAll(Set.of(accepted));
            return this;
        }

        /**
         * Sets which clients can connect over TCP. Default: nobody.
         *
         * @param policy the policy
         * @return this builder
         * @throws IllegalStateException if the builder is for a serial line
         */
        public Builder connections(ConnectionPolicy policy) {
            tcpOnly();
            this.connections = Objects.requireNonNull(policy, "policy");
            return this;
        }

        /**
         * Sets which requests that change nothing are permitted. Default: all. A refused request gets exception 01.
         *
         * @param policy the policy
         * @return this builder
         */
        public Builder reads(RequestPolicy policy) {
            this.reads = Objects.requireNonNull(policy, "policy");
            return this;
        }

        /**
         * Sets which writes are permitted: functions 05, 06, 15, 16, 21, 22 and 23. Default: none. A refused write
         * gets exception 01 (illegal function).
         *
         * {@snippet class=JavadocSnippetsTest region=write-policy}
         *
         * @param policy the policy
         * @return this builder
         */
        public Builder writes(RequestPolicy policy) {
            this.writes = Objects.requireNonNull(policy, "policy");
            return this;
        }

        /**
         * Sets which diagnostics functions that change the device are permitted: restart, listen only, clear
         * counters and ASCII delimiter. Default: none. The other diagnostics functions follow the read policy.
         *
         * @param policy the policy
         * @return this builder
         */
        public Builder diagnosticControl(RequestPolicy policy) {
            this.diagnosticControl = Objects.requireNonNull(policy, "policy");
            return this;
        }

        /**
         * Sets if the serial line functions 07, 08, 11, 12 and 17 are served. Default: on with serial frames, off with
         * Modbus TCP. A function that is not served gets exception 01.
         *
         * @param serve {@code true} to serve them
         * @return this builder
         */
        public Builder serialLineFunctions(boolean serve) {
            this.serialFunctions = Optional.of(serve);
            return this;
        }

        /**
         * Sets the limits of TCP connections: in total, and from one client address. Default 32 in total and 8 for
         * one address.
         *
         * @param total   1 to 10000
         * @param perPeer 1 to {@code total}
         * @return this builder
         * @throws IllegalArgumentException if a number is out of range
         */
        public Builder maxConnections(int total, int perPeer) {
            this.maxConnections = range(total, 1, 10_000);
            this.maxPerPeer = range(perPeer, 1, total);
            return this;
        }

        /**
         * Sets what happens to a new connection at the total limit. On: the connection that is idle for the longest
         * time closes, and the new one is accepted, as the TCP implementation guide recommends. Off: the new one is
         * refused. Default on.
         *
         * @param evict {@code true} to close the connection that is idle for the longest time
         * @return this builder
         */
        public Builder closeIdleAtLimit(boolean evict) {
            this.evictIdle = evict;
            return this;
        }

        /**
         * Sets how many requests the server handles at the same time, for all connections together. One more gets
         * exception 06 (server device busy). Default 16.
         *
         * @param requests 1 to 1000
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder maxConcurrentRequests(int requests) {
            this.maxConcurrentRequests = range(requests, 1, 1000);
            return this;
        }

        /**
         * Sets how many requests of one connection the server handles in a second. More get exception 06 (server
         * device busy). Default 1000.
         *
         * @param requests 1 to 1000000
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder maxRequestsPerSecond(int requests) {
            this.maxRequestsPerSecond = range(requests, 1, 1_000_000);
            return this;
        }

        /**
         * Sets the longest silence of a TCP connection. The server then closes it. Default 10 min.
         *
         * @param timeout 1 ms to 24 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder idleTimeout(Duration timeout) {
            this.idleTimeout = duration(timeout);
            return this;
        }

        /**
         * Sets the longest time to receive one request once its first byte arrived, and the longest time of a TLS
         * handshake. Default 10 s.
         *
         * @param timeout 1 ms to 24 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder receiveTimeout(Duration timeout) {
            this.receiveTimeout = duration(timeout);
            return this;
        }

        /**
         * Sets the longest time to send one response. Default 10 s.
         *
         * @param timeout 1 ms to 24 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder writeTimeout(Duration timeout) {
            this.writeTimeout = duration(timeout);
            return this;
        }

        /**
         * Sets the silence that ends an incomplete RTU frame, on a serial line and in serial frames over TCP. The
         * server never uses less than the inter-frame delay of the line settings. Default 50 ms.
         *
         * @param silence 1 ms to 24 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder frameSilence(Duration silence) {
            this.frameSilence = duration(silence);
            return this;
        }

        /**
         * Sets the longest time between two characters of an ASCII frame, on a serial line and in serial frames over
         * TCP. Default 1 s.
         *
         * @param gap 1 ms to 24 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder asciiCharacterTimeout(Duration gap) {
            this.asciiGap = duration(gap);
            return this;
        }

        /**
         * Sets the wait before a failed serial line is opened again. Default 1 s.
         *
         * @param delay 1 ms to 24 h
         * @return this builder
         * @throws IllegalArgumentException if the time is out of range
         */
        public Builder reopenDelay(Duration delay) {
            this.reopenDelay = duration(delay);
            return this;
        }

        /**
         * Accepts faults of clients. Default: none, the server is strict. Each call replaces the previous one. When
         * the server refuses a fault that a tolerance accepts, the log names the flag to add.
         * {@link ServerTolerance#PROTOCOL_ID} applies to Modbus TCP only: {@link #build()} checks it.
         *
         * {@snippet class=JavadocSnippetsTest region=tolerate}
         *
         * @param faults the faults to accept; none to accept no fault
         * @return this builder
         */
        public Builder tolerate(ServerTolerance... faults) {
            tolerances.clear();
            Collections.addAll(tolerances, faults);
            return this;
        }

        /**
         * Whether to log a report of each protocol anomaly: a request that the server refuses because it does not
         * decode, or an MBAP header that it cannot read. Each report is one line on the {@link System.Logger}
         * {@code com.monindo.protocol.modbus.anomaly}, at level WARNING: a sentence that asks you to open an issue,
         * then the report as JSON. The report holds the request, without the contents of file records and the data
         * of device-specific functions, and with another address in place of the client's. The server sends nothing
         * anywhere. A report is logged once for the same anomaly, then at most once an hour; at most ten reports are
         * logged in a minute. Default: {@code false}.
         *
         * @param enabled whether to log the reports
         * @return this builder
         */
        public Builder anomalyReports(boolean enabled) {
            this.anomalyReports = enabled;
            return this;
        }

        /**
         * Sets the receiver of diagnostic events. Default: none. Without a listener, the events still go to the log
         * and to the counters of {@link ModbusServer#statistics()}.
         *
         * @param listener the listener
         * @return this builder
         */
        public Builder listener(DiagnosticListener listener) {
            this.listener = Objects.requireNonNull(listener, "listener");
            return this;
        }

        /**
         * Creates the server. It opens nothing: call {@link ModbusServer#start()}.
         *
         * @return a new server
         * @throws IllegalStateException if serial frames over TCP have no {@link #units(UnitId...)} with slave
         *                               addresses, or if {@link ServerTolerance#PROTOCOL_ID} is set for serial
         *                               frames
         */
        public ModbusServer build() {
            if (framing != null && (units.isEmpty() || !units.stream().allMatch(UnitId::isSerialSlave))) {
                throw new IllegalStateException("serial frames need units() with slave addresses 1-247");
            }
            if (tolerances.contains(ServerTolerance.PROTOCOL_ID) && (channels != null || framing != null)) {
                throw new IllegalStateException("PROTOCOL_ID applies to Modbus TCP only");
            }
            return new ModbusServer(this);
        }

        InetSocketAddress address() {
            return address;
        }

        private void tcpOnly() {
            if (channels != null) {
                throw new IllegalStateException("this setting applies to TCP only");
            }
        }

        private static Duration duration(Duration value) {
            if (value.toMillis() < 1 || value.compareTo(Duration.ofHours(24)) > 0) {
                throw new IllegalArgumentException("duration out of range: " + value);
            }
            return value;
        }

        private static int range(int value, int min, int max) {
            if (value < min || value > max) {
                throw new IllegalArgumentException("setting out of range " + min + "-" + max + ": " + value);
            }
            return value;
        }
    }
}
