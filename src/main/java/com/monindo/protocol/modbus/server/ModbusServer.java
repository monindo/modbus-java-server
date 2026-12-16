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
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

/**
 * A Modbus server (slave) over TCP, TLS or a serial line.
 *
 * <p>It is closed by default: a TCP server accepts no connection until the builder sets a connection policy, and no
 * server accepts a write, or a diagnostics function that changes the device, until the builder sets that policy.
 * Broadcasts get no answer. No port or line is opened before {@link #start()}.
 */
public final class ModbusServer implements AutoCloseable {

    private enum State { NEW, RUNNING, CLOSED }

    private final Builder settings;
    private final Events events;
    private final Processor processor;
    private State state = State.NEW;
    private volatile boolean running;
    private TcpListener listener;
    private ScheduledThreadPoolExecutor scheduler;
    private Thread serialThread;
    private volatile SerialChannel serialChannel;

    private ModbusServer(Builder builder) {
        this.settings = new Builder(builder);
        this.events = new Events(builder.listener);
        boolean serialFrames = builder.channels != null || builder.framing != null;
        this.processor = new Processor(builder.model, builder.reads, builder.writes, builder.diagnosticControl,
                builder.serialFunctions.orElse(serialFrames), Set.copyOf(builder.tolerances), events);
    }

    /**
     * Starts a Modbus TCP server.
     *
     * @param address the address and port to bind; there is no default address. The usual port is 502, or 802 with
     *                TLS. Port 0 takes a free port
     * @param model   the data
     * @return a builder
     */
    public static Builder tcp(InetSocketAddress address, ModbusDataModel model) {
        Builder b = new Builder();
        b.address = Objects.requireNonNull(address, "address");
        b.model = Objects.requireNonNull(model, "model");
        return b;
    }

    /**
     * Starts a Modbus TCP server on the usual port: 502, or 802 once {@link Builder#tls} is set.
     *
     * @param bindAddress the local address to bind; there is no default
     * @param model       the data
     * @return a builder
     */
    public static Builder tcp(InetAddress bindAddress, ModbusDataModel model) {
        Builder b = tcp(new InetSocketAddress(Objects.requireNonNull(bindAddress, "bindAddress"), 502), model);
        b.usualPort = true;
        return b;
    }

    /**
     * Starts a slave on a serial line, or on a gateway channel.
     *
     * @param channels the source of channels; the server asks for a new one when the line failed
     * @param mode     RTU or ASCII
     * @param settings the line settings
     * @param unit     the slave address, 1 to 247
     * @param model    the data
     * @return a builder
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
        b.units.add(unit);
        b.model = Objects.requireNonNull(model, "model");
        return b;
    }

    /**
     * Opens the port or the line and starts to serve.
     *
     * @throws IOException if the port or the line cannot be opened
     */
    public synchronized void start() throws IOException {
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
                    settings.idleTimeout, settings.receiveTimeout, settings.writeTimeout,
                    settings.maxConcurrentRequests, settings.maxRequestsPerSecond, Set.copyOf(settings.units),
                    settings.tolerances.contains(ServerTolerance.PROTOCOL_ID)),
                    processor, events, scheduler);
            } catch (IOException e) {
                scheduler.shutdownNow();
                throw e;
            }
            running = true;
        } else {
            SerialChannel channel = openLine();
            running = true;
            serialThread = Thread.ofVirtual().name("modbus-server-serial").start(() -> serveLine(channel));
        }
        state = State.RUNNING;
    }

    /**
     * Gives the local TCP port.
     *
     * @return the port
     */
    public synchronized int port() {
        if (state != State.RUNNING || listener == null) {
            throw new IllegalStateException("no TCP port");
        }
        return listener.port();
    }

    /**
     * Gives the number of open TCP connections.
     *
     * @return the number
     */
    public synchronized int connections() {
        return listener == null ? 0 : listener.connections();
    }

    /**
     * Gives the counters.
     *
     * @return a copy
     */
    public Statistics statistics() {
        return events.statistics();
    }

    private SerialChannel openLine() throws IOException {
        SerialChannel channel = settings.channels.get();
        try {
            channel.open(settings.line);
        } catch (IOException e) {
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
                        Set.copyOf(settings.units), processor, diagnostics, Optional.empty(), events)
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

    /** Closes the port or the line and all connections. */
    @Override
    public synchronized void close() {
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
            closeQuietly(serialChannel);
            serialThread.interrupt();
            try {
                serialThread.join(Duration.ofSeconds(2));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        events.close();
    }

    private static void closeQuietly(SerialChannel channel) {
        try {
            channel.close();
        } catch (IOException e) {
            System.getLogger(ModbusServer.class.getName()).log(System.Logger.Level.DEBUG, "close failed", e);
        }
    }

    /** The settings of a server. Each bound has a default. */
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
            listener = b.listener;
        }

        /**
         * Uses Modbus/TCP Security: a client needs a certificate, and its role goes to the policies.
         *
         * @param settings the TLS settings
         * @return this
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
         * Serves serial frames on the TCP port instead of Modbus TCP, as a serial gateway does. It needs
         * {@link #units}. There is no TLS in this form.
         *
         * @param mode RTU or ASCII
         * @return this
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
         * Answers only for these units. A TCP server answers for every unit id by default, and exception 0B for
         * another one once this is set.
         *
         * @param accepted the units
         * @return this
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
         * Sets who can connect. Default: nobody.
         *
         * @param policy the policy
         * @return this
         */
        public Builder connections(ConnectionPolicy policy) {
            tcpOnly();
            this.connections = Objects.requireNonNull(policy, "policy");
            return this;
        }

        /**
         * Sets which reads are permitted. Default: all.
         *
         * @param policy the policy
         * @return this
         */
        public Builder reads(RequestPolicy policy) {
            this.reads = Objects.requireNonNull(policy, "policy");
            return this;
        }

        /**
         * Sets which writes are permitted. Default: none.
         *
         * @param policy the policy
         * @return this
         */
        public Builder writes(RequestPolicy policy) {
            this.writes = Objects.requireNonNull(policy, "policy");
            return this;
        }

        /**
         * Sets which diagnostics functions that change the device are permitted: restart, listen only, clear
         * counters and ASCII delimiter. Default: none.
         *
         * @param policy the policy
         * @return this
         */
        public Builder diagnosticControl(RequestPolicy policy) {
            this.diagnosticControl = Objects.requireNonNull(policy, "policy");
            return this;
        }

        /**
         * Sets if functions 07, 08, 11, 12 and 17 are served. Default: with serial frames only.
         *
         * @param serve {@code true} to serve them
         * @return this
         */
        public Builder serialLineFunctions(boolean serve) {
            this.serialFunctions = Optional.of(serve);
            return this;
        }

        /**
         * Sets the connection limits. Default 32 in total and 8 for one peer.
         *
         * @param total   1 to 10000
         * @param perPeer 1 to {@code total}
         * @return this
         */
        public Builder maxConnections(int total, int perPeer) {
            this.maxConnections = range(total, 1, 10_000);
            this.maxPerPeer = range(perPeer, 1, total);
            return this;
        }

        /**
         * Sets if the connection that is idle longest closes to admit a new one at the total limit. Default on, as
         * the implementation guide recommends. Off refuses the new one.
         *
         * @param evict the choice
         * @return this
         */
        public Builder closeIdleAtLimit(boolean evict) {
            this.evictIdle = evict;
            return this;
        }

        /**
         * Sets how many requests run at the same time. One more gets exception 06. Default 16.
         *
         * @param requests 1 to 1000
         * @return this
         */
        public Builder maxConcurrentRequests(int requests) {
            this.maxConcurrentRequests = range(requests, 1, 1000);
            return this;
        }

        /**
         * Sets how many requests of one connection are served in a second. More get exception 06. Default 1000.
         *
         * @param requests 1 to 1000000
         * @return this
         */
        public Builder maxRequestsPerSecond(int requests) {
            this.maxRequestsPerSecond = range(requests, 1, 1_000_000);
            return this;
        }

        /**
         * Sets the longest silence of a connection. Default 10 min.
         *
         * @param timeout 1 ms to 24 h
         * @return this
         */
        public Builder idleTimeout(Duration timeout) {
            this.idleTimeout = duration(timeout);
            return this;
        }

        /**
         * Sets the longest time to receive one request, and for a TLS handshake. Default 10 s.
         *
         * @param timeout 1 ms to 24 h
         * @return this
         */
        public Builder receiveTimeout(Duration timeout) {
            this.receiveTimeout = duration(timeout);
            return this;
        }

        /**
         * Sets the longest time to send one response. Default 10 s.
         *
         * @param timeout 1 ms to 24 h
         * @return this
         */
        public Builder writeTimeout(Duration timeout) {
            this.writeTimeout = duration(timeout);
            return this;
        }

        /**
         * Sets the silence that ends an incomplete RTU frame on a serial line. Default 50 ms.
         *
         * @param silence 1 ms to 24 h
         * @return this
         */
        public Builder frameSilence(Duration silence) {
            this.frameSilence = duration(silence);
            return this;
        }

        /**
         * Sets the longest time between two ASCII characters on a serial line. Default 1 s.
         *
         * @param gap 1 ms to 24 h
         * @return this
         */
        public Builder asciiCharacterTimeout(Duration gap) {
            this.asciiGap = duration(gap);
            return this;
        }

        /**
         * Sets the wait before a failed serial line is opened again. Default 1 s.
         *
         * @param delay 1 ms to 24 h
         * @return this
         */
        public Builder reopenDelay(Duration delay) {
            this.reopenDelay = duration(delay);
            return this;
        }

        /**
         * Accepts faults of clients. Default: none, the server is strict. Each call replaces the previous one.
         * {@link ServerTolerance#PROTOCOL_ID} applies to Modbus TCP only.
         * A refusal by strict mode gives the flag to add here, in the log.
         *
         * @param faults the faults to accept
         * @return this
         */
        public Builder tolerate(ServerTolerance... faults) {
            tolerances.clear();
            Collections.addAll(tolerances, faults);
            return this;
        }

        /**
         * Sets the receiver of diagnostic events.
         *
         * @param listener the listener
         * @return this
         */
        public Builder listener(DiagnosticListener listener) {
            this.listener = Objects.requireNonNull(listener, "listener");
            return this;
        }

        /**
         * Creates the server. It opens nothing.
         *
         * @return the server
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
