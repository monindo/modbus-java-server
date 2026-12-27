package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.codec.DiagnosticsSubFunction;
import java.util.ArrayDeque;
import java.util.Deque;

/** The counters, the event log and the listen-only mode of a serial line device. */
final class Diagnostics {

    private static final int LOG_MAX = 64;

    private int busMessages;
    private int communicationErrors;
    private int exceptionErrors;
    private int serverMessages;
    private int noResponses;
    private int events;
    private boolean listenOnly;
    private final Deque<Integer> log = new ArrayDeque<>();

    synchronized boolean listenOnly() {
        return listenOnly;
    }

    synchronized void busMessage() {
        busMessages = next(busMessages);
    }

    /** Messages for other devices passed on the line. */
    synchronized void busMessages(long count) {
        busMessages = (int) (busMessages + count) & 0xFFFF;
    }

    synchronized void communicationErrors(long count) {
        for (long i = 0; i < Math.min(count, LOG_MAX); i++) {
            log(0x80 | 0x02 | (listenOnly ? 0x20 : 0));
        }
        communicationErrors = (int) (communicationErrors + count) & 0xFFFF;
    }

    /** A request for this device arrived. */
    synchronized void received(boolean broadcast) {
        serverMessages = next(serverMessages);
        log(0x80 | (broadcast ? 0x40 : 0) | (listenOnly ? 0x20 : 0));
    }

    /**
     * A request was handled.
     *
     * @param exception    the exception code, or 0
     * @param answered     a response goes to the line
     * @param countsAsEvent {@code false} for the event counter request
     */
    synchronized void handled(int exception, boolean answered, boolean countsAsEvent) {
        if (exception != 0) {
            exceptionErrors = next(exceptionErrors);
        } else if (countsAsEvent) {
            events = next(events);
        }
        if (!answered) {
            noResponses = next(noResponses);
            return;
        }
        int event = 0x40;
        if (exception >= 1 && exception <= 3) {
            event |= 0x01;
        } else if (exception == 4) {
            event |= 0x02;
        } else if (exception == 5 || exception == 6) {
            event |= 0x04;
        } else if (exception == 7) {
            event |= 0x08;
        }
        log(event);
    }

    synchronized int eventCount() {
        return events;
    }

    synchronized int messageCount() {
        return busMessages;
    }

    synchronized DataBytes eventLog() {
        byte[] bytes = new byte[log.size()];
        int i = 0;
        for (int event : log) {
            bytes[i++] = (byte) event;
        }
        return DataBytes.of(bytes);
    }

    synchronized void forceListenOnly() {
        listenOnly = true;
        log(0x04);
    }

    synchronized void restart(boolean clearLog) {
        clear();
        events = 0;
        listenOnly = false;
        if (clearLog) {
            log.clear();
        }
        log(0x00);
    }

    synchronized void clear() {
        busMessages = 0;
        communicationErrors = 0;
        exceptionErrors = 0;
        serverMessages = 0;
        noResponses = 0;
    }

    /** The value of a counter sub-function. */
    synchronized int counter(int subFunction) {
        return switch (subFunction) {
            case DiagnosticsSubFunction.BUS_MESSAGE_COUNT -> busMessages;
            case DiagnosticsSubFunction.BUS_COMMUNICATION_ERROR_COUNT -> communicationErrors;
            case DiagnosticsSubFunction.BUS_EXCEPTION_ERROR_COUNT -> exceptionErrors;
            case DiagnosticsSubFunction.SERVER_MESSAGE_COUNT -> serverMessages;
            case DiagnosticsSubFunction.SERVER_NO_RESPONSE_COUNT -> noResponses;
            default -> 0;
        };
    }

    private void log(int event) {
        log.addFirst(event);
        while (log.size() > LOG_MAX) {
            log.removeLast();
        }
    }

    private static int next(int counter) {
        return counter + 1 & 0xFFFF;
    }
}
