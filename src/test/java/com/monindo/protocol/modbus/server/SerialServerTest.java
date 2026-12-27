package com.monindo.protocol.modbus.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.AsciiFramer;
import com.monindo.protocol.modbus.codec.RtuFramer;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.serial.Parity;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.support.PipeChannel;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class SerialServerTest {

    private static final UnitId SLAVE = new UnitId(5);

    private final InMemoryDataModel data = new InMemoryDataModel(100);
    private final List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
    private final PipeChannel[] line = PipeChannel.pair();
    private ModbusServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.close();
        }
    }

    private ModbusServer.Builder slave(SerialMode mode) {
        return ModbusServer.serial(() -> line[0], mode, SerialSettings.DEFAULT, SLAVE, new Device(data))
                .listener(events::add).reopenDelay(Duration.ofMillis(20));
    }

    private void start(ModbusServer.Builder builder) throws IOException {
        server = builder.build();
        server.start();
    }

    private static final class Device extends Forwarding {

        Device(ModbusDataModel next) {
            super(next);
        }

        @Override
        public int exceptionStatus(RequestContext context) {
            return 0x6D;
        }

        @Override
        public DataBytes serverId(RequestContext context) {
            return DataBytes.of((byte) 1, (byte) 0xFF);
        }

        @Override
        public RegisterValues readFifoQueue(RequestContext context, int address) {
            throw new ModbusDataException(new ExceptionCode(address));
        }
    }

    private void send(int unit, String pdu) throws IOException {
        line[1].write(RtuFramer.encode(new UnitId(unit), HexFormat.of().parseHex(pdu)));
    }

    private byte[] read(Duration wait) throws IOException {
        byte[] buffer = new byte[600];
        int count = line[1].read(buffer, 0, buffer.length, wait);
        return Arrays.copyOf(buffer, count);
    }

    /** Sends a request and gives the response PDU, or "none". */
    private String exchange(String pdu) throws Exception {
        send(SLAVE.value(), pdu);
        byte[] answer = read(Duration.ofMillis(600));
        Thread.sleep(5);
        if (answer.length == 0) {
            return "none";
        }
        assertThat(answer[0]).isEqualTo((byte) SLAVE.value());
        assertThat(RtuFramer.decode(answer).address()).isEqualTo(SLAVE);
        return HexFormat.of().formatHex(RtuFramer.decode(answer).pdu().toByteArray());
    }

    @Test
    @Requirement({"REQ-SER-002", "REQ-SER-004", "REQ-SER-005", "SEC-WRITE-001"})
    void aSlaveAnswersOnlyItsOwnAddressAndNeverABroadcast() throws Exception {
        start(slave(SerialMode.RTU).writes(RequestPolicy.allowAll()));
        send(6, "0300000001");
        send(0, "0600010007");
        assertThat(read(Duration.ofMillis(200))).isEmpty();
        // The broadcast was executed.
        assertThat(exchange("0300010001")).isEqualTo("03020007");
        send(0, "0600000000" + "00");
        send(0, "03ffff0002");
        assertThat(read(Duration.ofMillis(200))).isEmpty();
        // A damaged request gets no answer.
        byte[] damaged = RtuFramer.encode(SLAVE, HexFormat.of().parseHex("0300000001"));
        damaged[damaged.length - 1] ^= 1;
        line[1].write(damaged);
        assertThat(read(Duration.ofMillis(200))).isEmpty();
        assertThat(server.statistics().serialChecksumErrors()).isPositive();
    }

    @Test
    @Requirement({"REQ-DIAG-003", "REQ-DIAG-004", "REQ-DIAG-005", "REQ-DIAG-006", "REQ-DIAG-007", "REQ-DIAG-008",
        "REQ-DIAG-010", "REQ-DIAG-011", "REQ-DIAG-012"})
    void theDiagnosticsOfASerialDevice() throws Exception {
        start(slave(SerialMode.RTU).diagnosticControl(RequestPolicy.allowAll()));
        assertThat(exchange("07")).isEqualTo("076d");
        assertThat(exchange("11")).isEqualTo("110201ff");
        assertThat(exchange("080000beef")).isEqualTo("080000beef");
        assertThat(exchange("03ffff0002")).isEqualTo("8302");
        // Events: 07, 17 and the loopback succeeded; the exception does not count.
        assertThat(exchange("0b")).isEqualTo("0b00000003");
        assertThat(exchange("08000b0000")).isEqualTo("08000b0006");
        assertThat(exchange("08000d0000")).isEqualTo("08000d0001");
        assertThat(exchange("08000e0000")).startsWith("08000e000");
        assertThat(exchange("08000f0000")).isEqualTo("08000f0000");
        assertThat(exchange("0800020000")).isEqualTo("0800020000");
        assertThat(exchange("0800120000")).isEqualTo("0800120000");
        assertThat(exchange("0c")).startsWith("0c");
        assertThat(exchange("0800140000")).isEqualTo("0800140000");
        assertThat(exchange("08000c0000")).isEqualTo("08000c0000");
        assertThat(exchange("08000a0000")).isEqualTo("08000a0000");
        assertThat(exchange("08000b0000")).isEqualTo("08000b0001");
        // A sub-function that the device does not have gets exception 01, whatever its data is.
        assertThat(exchange("0800150000")).isEqualTo("8801");
        assertThat(exchange("0800150001")).isEqualTo("8801");
        assertThat(exchange("08000b0001")).isEqualTo("8803");
        assertThat(exchange("0800010001")).isEqualTo("8803");
        assertThat(exchange("080003" + "4101")).isEqualTo("8803");
    }

    @Test
    @Requirement({"REQ-DIAG-004", "SEC-DIAG-001"})
    @Tag("security")
    void listenOnlyNeedsPermissionAndEndsWithARestart() throws Exception {
        start(slave(SerialMode.RTU));
        for (String control : List.of("0800010000", "0800040000", "08000a0000", "0800030a00", "0800140000")) {
            assertThat(exchange(control)).isEqualTo("8801");
        }
        server.close();
        PipeChannel[] again = PipeChannel.pair();
        line[0] = again[0];
        line[1] = again[1];
        start(slave(SerialMode.RTU).diagnosticControl(RequestPolicy.allowAll()).writes(RequestPolicy.allowAll()));
        assertThat(exchange("0800040000")).isEqualTo("none");
        assertThat(exchange("0600010007")).isEqualTo("none");
        // The restart that ends listen-only mode gets no answer.
        assertThat(exchange("080001ff00")).isEqualTo("none");
        assertThat(exchange("0300010001")).isEqualTo("03020000");
        assertThat(exchange("0800010000")).isEqualTo("0800010000");
    }

    @Test
    @Requirement("REQ-DIAG-008")
    void theEventLogTellsWhichExceptionWasSent() throws Exception {
        start(slave(SerialMode.RTU));
        // The model answers the exception code that is the address of the request: 2, 4, 6 and 7.
        for (int code : new int[] {2, 4, 6, 7}) {
            assertThat(exchange("18000" + code)).isEqualTo("980" + code);
        }
        // The most recent event is first: this request, then a send event and a receive event for each exception.
        assertThat(exchange("0c"))
                .startsWith("0c0f" + "0000" + "0000" + "0005" + "80" + "4880" + "4480" + "4280" + "4180");
    }

    @Test
    @Requirement({"REQ-DIAG-004", "REQ-DIAG-005"})
    void aDeviceInListenOnlyModeSendsNothing() throws Exception {
        start(slave(SerialMode.RTU).diagnosticControl(RequestPolicy.allowAll()));
        assertThat(exchange("0800040000")).isEqualTo("none");
        // Requests that get an exception response in normal mode: a wrong quantity, a wrong length, a write that the
        // policy refuses, an unknown function and a restart with a wrong value.
        for (String refused : List.of("0300000000", "03000000", "0600010007", "410102", "0800010001", "08")) {
            assertThat(exchange(refused)).as(refused).isEqualTo("none");
        }
        assertThat(exchange("080001ff00")).isEqualTo("none");
        assertThat(exchange("0300000000")).isEqualTo("8303");
    }

    @Test
    @Requirement("REQ-SER-005")
    @Tag("security")
    void theResponsesOfOtherSlavesAreNotRequests() throws Exception {
        start(slave(SerialMode.RTU).writes(RequestPolicy.allowAll()).diagnosticControl(RequestPolicy.allowAll()));
        // The master reads slave 6, whose registers hold a write to this slave. Then it asks this slave at once.
        byte[] hidden = RtuFramer.encode(SLAVE, HexFormat.of().parseHex("0600010007"));
        send(6, "0300000004");
        line[1].write(RtuFramer.encode(new UnitId(6), join(HexFormat.of().parseHex("0308"), hidden)));
        assertThat(exchange("0300010001")).isEqualTo("03020000");
        // An exception response of slave 6, and the next request without a silence.
        send(6, "03ffff0002");
        send(6, "8302");
        assertThat(exchange("0300010001")).isEqualTo("03020000");
        assertThat(server.statistics().serialChecksumErrors()).isZero();
        // The bus message count has the requests and the responses of slave 6.
        assertThat(exchange("08000b0000")).isEqualTo("08000b0007");
        assertThat(exchange("08000c0000")).isEqualTo("08000c0000");
    }

    private static byte[] join(byte[] first, byte[] second) {
        byte[] all = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, all, first.length, second.length);
        return all;
    }

    @Test
    @Requirement("REQ-ASC-005")
    void theAsciiDelimiterChangesAfterTheAnswer() throws Exception {
        start(slave(SerialMode.ASCII).diagnosticControl(RequestPolicy.allowAll()));
        line[1].write(AsciiFramer.encode(SLAVE, HexFormat.of().parseHex("0800032300")));
        assertThat(read(Duration.ofSeconds(2))).isEqualTo(
                AsciiFramer.encode(SLAVE, HexFormat.of().parseHex("0800032300")));
        line[1].write(AsciiFramer.encode(SLAVE, HexFormat.of().parseHex("0300000001"), '#'));
        assertThat(read(Duration.ofSeconds(2))).isEqualTo(
                AsciiFramer.encode(SLAVE, HexFormat.of().parseHex("03020000"), '#'));
        line[1].write(AsciiFramer.encode(SLAVE, HexFormat.of().parseHex("0800034100"), '#'));
        assertThat(read(Duration.ofSeconds(2))).isEqualTo(
                AsciiFramer.encode(SLAVE, HexFormat.of().parseHex("8803"), '#'));
    }

    @Test
    void aFailedLineOpensAgain() throws Exception {
        start(slave(SerialMode.RTU));
        line[1].write(new byte[0]);
        line[0].failWrite = true;
        assertThat(exchange("0300000001")).isEqualTo("none");
        line[0].failWrite = false;
        line[0].discardInput();
        Thread.sleep(100);
        assertThat(exchange("0300000001")).isEqualTo("03020000");
        assertThat(events).extracting(DiagnosticEvent::type)
                .contains(DiagnosticEvent.Type.DISCONNECTED, DiagnosticEvent.Type.RECONNECTED);
    }

    /** An unchecked exception while the line opens again closes that channel, and the server tries again. */
    @Test
    @Tag("security")
    @Requirement("SEC-AVAIL-001")
    void anUncheckedFailureOfAnOpenLeavesNoChannelOpen() throws Exception {
        AtomicInteger opens = new AtomicInteger();
        AtomicInteger closes = new AtomicInteger();
        start(ModbusServer.serial(() -> new SerialChannel() {
            @Override
            public void open(SerialSettings settings) throws IOException {
                if (opens.incrementAndGet() == 2) {
                    throw new IllegalStateException("scripted");
                }
                line[0].open(settings);
            }

            @Override
            public int read(byte[] buffer, int offset, int length, Duration timeout) throws IOException {
                return line[0].read(buffer, offset, length, timeout);
            }

            @Override
            public void write(byte[] data) throws IOException {
                line[0].write(data);
            }

            @Override
            public void discardInput() {
                line[0].discardInput();
            }

            @Override
            public void close() {
                closes.incrementAndGet();
            }
        }, SerialMode.RTU, SerialSettings.DEFAULT, SLAVE, new Device(data)).reopenDelay(Duration.ofMillis(20)));
        line[0].fail();
        for (int i = 0; i < 500 && opens.get() < 3; i++) {
            Thread.sleep(10);
        }
        assertThat(opens).hasValue(3);
        assertThat(closes).hasValue(2);
        assertThat(exchange("0300000001")).isEqualTo("03020000");
    }

    @Test
    void settingsAreChecked() {
        assertThatIllegalArgumentException().isThrownBy(() -> ModbusServer.serial(() -> line[0], SerialMode.RTU,
                SerialSettings.DEFAULT, UnitId.BROADCAST, data));
        assertThatIllegalStateException()
                .isThrownBy(() -> slave(SerialMode.RTU).connections(ConnectionPolicy.allowAll()));
        assertThatIllegalArgumentException().isThrownBy(() -> slave(SerialMode.RTU).units(new UnitId(248)));
        slave(SerialMode.RTU).units(new UnitId(1), new UnitId(2)).build().close();
        line[0].failOpen = true;
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> start(slave(SerialMode.RTU)))
                .isInstanceOf(IOException.class);
    }

    /** A channel can block in native code: no call of it is on a virtual thread, whoever calls the server. */
    @Test
    void noCallOfAChannelIsOnAVirtualThread() throws Exception {
        List<String> calls = new CopyOnWriteArrayList<>();
        SerialChannel noted = (SerialChannel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {SerialChannel.class}, (proxy, method, args) -> {
                    calls.add(method.getName() + (Thread.currentThread().isVirtual() ? " virtual" : ""));
                    try {
                        return method.invoke(line[0], args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        server = ModbusServer.serial(() -> noted, SerialMode.RTU, SerialSettings.DEFAULT, SLAVE, new Device(data))
                .build();
        CompletableFuture<Void> started = new CompletableFuture<>();
        Thread.startVirtualThread(() -> {
            try {
                server.start();
                started.complete(null);
            } catch (IOException e) {
                started.completeExceptionally(e);
            }
        });
        started.get(10, TimeUnit.SECONDS);
        assertThat(exchange("0300000001")).isEqualTo("03020000");
        assertThat(server.statistics().unit(SLAVE).successes()).isEqualTo(1);
        Thread.startVirtualThread(server::close).join();
        assertThat(calls).contains("open", "read", "write", "close").noneMatch(call -> call.endsWith("virtual"));
    }

    /** The caller waits for another thread: each way that the open can fail must reach it. */
    @Test
    void theFailureOfTheOpenReachesTheCaller() {
        List<Throwable> failures = List.of(new IOException("in use"), new IllegalStateException("bug"),
                new UnsatisfiedLinkError("no native library"));
        for (Throwable failure : failures) {
            SerialChannel broken = (SerialChannel) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {SerialChannel.class}, (proxy, method, args) -> {
                        if (method.getName().equals("open")) {
                            throw failure;
                        }
                        return null;
                    });
            try (ModbusServer refused = ModbusServer.serial(() -> broken, SerialMode.RTU, SerialSettings.DEFAULT,
                    SLAVE, new Device(data)).build()) {
                Throwable thrown = catchThrowable(refused::start);
                assertThat(thrown).isInstanceOf(IOException.class);
                assertThat(failure instanceof IOException ? thrown : thrown.getCause()).isSameAs(failure);
            }
        }
    }

    @Test
    void rtuNeedsEightDataBits() {
        SerialSettings seven = new SerialSettings(9600, 7, Parity.EVEN, 1);
        assertThatIllegalArgumentException().isThrownBy(
                () -> ModbusServer.serial(() -> line[0], SerialMode.RTU, seven, SLAVE, data))
                .withMessageContaining("8 data bits");
        ModbusServer.serial(() -> line[0], SerialMode.ASCII, seven, SLAVE, data);
    }
}
