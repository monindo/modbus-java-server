package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.AsciiDecoder;
import com.monindo.protocol.modbus.codec.SerialFrame;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.transport.Events;
import com.monindo.protocol.modbus.transport.SerialLink;
import java.io.IOException;
import java.net.InetAddress;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * A slave on one open channel: it answers the requests for its units and never a broadcast. Other slaves can share the
 * line: their requests and their responses pass, and the session counts them only.
 */
final class SerialSession {

    private static final Duration POLL = Duration.ofMillis(100);

    /** Sends the answer of a request; an empty answer is not sent. */
    @FunctionalInterface
    interface Reply {
        void send(byte[] response) throws IOException;
    }

    /** What stands between a request and its answer: the limits of a TCP connection, or nothing on a serial line. */
    @FunctionalInterface
    interface Admission {
        Admission NONE = (unit, pdu, handle, reply) -> reply.send(handle.get());

        void exchange(UnitId unit, byte[] pdu, Supplier<byte[]> handle, Reply reply) throws IOException;
    }

    private final Admission admission;
    private final Processor processor;
    private final Set<UnitId> units;
    private final Events events;
    private final SerialLink link;
    private final Processor.Source source;
    private final Diagnostics diagnostics;
    private final SerialMode mode;
    private int pendingDelimiter = -1;

    SerialSession(SerialChannel channel, SerialMode mode, SerialSettings settings, Duration silence,
            Duration asciiGap, Set<UnitId> units, Processor processor, Diagnostics diagnostics,
            Optional<InetAddress> peer, Events events, Admission admission) {
        this.processor = processor;
        this.units = units;
        this.events = events;
        this.admission = admission;
        this.mode = mode;
        this.diagnostics = diagnostics;
        this.link = new SerialLink(channel, mode, settings, units, silence, asciiGap, events);
        this.source = new Processor.Source(peer, peer.map(InetAddress::getHostAddress).orElse("serial"),
                Optional.empty(), diagnostics, delimiter -> pendingDelimiter = AsciiDecoder.requireDelimiter(delimiter),
                mode.name().toLowerCase(Locale.ROOT));
    }

    /**
     * Serves requests until {@code running} is false.
     *
     * @param idle the longest time without a frame, or zero for no limit
     */
    void run(BooleanSupplier running, Duration idle) throws IOException {
        long lastFrame = System.nanoTime();
        long errors = 0;
        long passed = 0;
        while (running.getAsBoolean()) {
            for (SerialFrame frame : link.poll(POLL)) {
                lastFrame = System.nanoTime();
                serve(frame);
            }
            long now = link.checksumErrors();
            diagnostics.communicationErrors(now - errors);
            errors = now;
            // The responses of the other slaves of the line are messages on the bus too.
            long others = link.passedResponses();
            diagnostics.busMessages(others - passed);
            passed = others;
            if (!idle.isZero() && System.nanoTime() - lastFrame > idle.toNanos()) {
                events.emit(DiagnosticEvent.Type.CONNECTION_REJECTED, source.name(), "idle connection closed");
                return;
            }
        }
    }

    private void serve(SerialFrame frame) throws IOException {
        diagnostics.busMessage();
        UnitId address = frame.address();
        boolean broadcast = address.equals(UnitId.BROADCAST);
        if (!broadcast && !units.contains(address)) {
            return;
        }
        diagnostics.received(broadcast);
        byte[] pdu = frame.pdu().toByteArray();
        admission.exchange(address, pdu, () -> processor.handle(source, address, pdu, broadcast), response -> {
            // A refusal by a limit has an answer also for a broadcast, which nobody gets.
            if (response.length > 0 && !broadcast) {
                link.send(address, response);
            }
        });
        if (pendingDelimiter >= 0 && mode == SerialMode.ASCII) {
            // The answer still has the old delimiter.
            link.asciiDelimiter(pendingDelimiter);
        }
        pendingDelimiter = -1;
    }
}
