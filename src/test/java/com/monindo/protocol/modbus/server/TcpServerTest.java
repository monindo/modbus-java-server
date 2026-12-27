package com.monindo.protocol.modbus.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.FileRecord;
import com.monindo.protocol.modbus.FileReference;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.codec.RtuFramer;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.serial.SerialMode;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class TcpServerTest {

    private final InMemoryDataModel data = new InMemoryDataModel(1000);
    private final List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
    private ModbusServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.close();
        }
    }

    private static InetSocketAddress loopback() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
    }

    private ModbusServer.Builder open(ModbusDataModel model) {
        return ModbusServer.tcp(loopback(), model).connections(ConnectionPolicy.allowAll()).listener(events::add);
    }

    private int start(ModbusServer.Builder builder) throws IOException {
        server = builder.build();
        server.start();
        return server.port();
    }

    private void awaitEvent(DiagnosticEvent.Type type) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            if (events.stream().anyMatch(e -> e.type() == type)) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no event " + type + " in " + events);
    }

    @Test
    @Tag("security")
    @Requirement({"SEC-WRITE-001", "SEC-NET-001"})
    void aServerWithoutSettingsAcceptsNobody() throws Exception {
        int port = start(ModbusServer.tcp(loopback(), data).listener(events::add));
        try (Peer peer = new Peer(port)) {
            assertThat(peer.receive()).isEqualTo("closed");
        }
        awaitEvent(DiagnosticEvent.Type.CONNECTION_REJECTED);
    }

    @Test
    @Tag("security")
    @Requirement("SEC-WRITE-001")
    void writesAreRefusedUntilAPolicyPermitsThem() throws Exception {
        int port = start(open(data));
        try (Peer peer = new Peer(port)) {
            for (String write : List.of("050001ff00", "0600010003", "0f00010001" + "0101", "100001000102000a",
                    "150906000400070001" + "06af", "16000100f20025", "1700000001000100010200ff")) {
                assertThat(peer.exchange(write)).isEqualTo("%02x01".formatted(Integer.parseInt(write.substring(0, 2),
                        16) | 0x80));
            }
            assertThat(peer.exchange("0300010001")).isEqualTo("03020000");
        }
        awaitEvent(DiagnosticEvent.Type.REQUEST_DENIED);
        assertThat(server.statistics().count(DiagnosticEvent.Type.REQUEST_DENIED)).isEqualTo(7);
    }

    @Test
    @Requirement({"REQ-PDU-010", "REQ-MBAP-004", "REQ-TCPC-011", "REQ-BITS-006", "REQ-REG-003", "REQ-REG-007",
        "REQ-REG-009", "REQ-MEI-003", "REQ-MEI-006"})
    void thePublishedFunctionsWorkOnTheTables() throws Exception {
        data.setDiscreteInput(3, true);
        data.setInputRegister(2, 7);
        data.setIdentification(0, DataBytes.of("V".getBytes()));
        data.setIdentification(1, DataBytes.of("P".getBytes()));
        data.setIdentification(2, DataBytes.of("1".getBytes()));
        int port = start(open(data).writes(RequestPolicy.allowAll()));
        try (Peer peer = new Peer(port)) {
            assertThat(peer.exchange("050001ff00")).isEqualTo("050001ff00");
            assertThat(peer.exchange("0f00020003" + "0105")).isEqualTo("0f00020003");
            assertThat(peer.exchange("0100000008")).isEqualTo("010116");
            assertThat(peer.exchange("0200000004")).isEqualTo("020108");
            assertThat(peer.exchange("0600010003")).isEqualTo("0600010003");
            assertThat(peer.exchange("10000200020400040005")).isEqualTo("1000020002");
            assertThat(peer.exchange("16000100f20025")).isEqualTo("16000100f20025");
            assertThat(peer.exchange("0300010003")).isEqualTo("0306" + "0007" + "0004" + "0005");
            assertThat(peer.exchange("0400020001")).isEqualTo("04020007");
            // Function 23 writes before it reads.
            assertThat(peer.exchange("1700010001000100010200ff")).isEqualTo("170200ff");
            assertThat(peer.exchange("2b0e0100")).isEqualTo("2b0e01810000030001560101500201" + "31");
            assertThat(peer.exchange("2b0e0401")).isEqualTo("2b0e048100000101" + "0150");
            assertThat(peer.exchange("2b0e0409")).isEqualTo("ab02");
            // A higher access level than the device has is answered at its level.
            assertThat(peer.exchange("2b0e0300")).startsWith("2b0e038100");
            // TCP unit 255 and 0 are served, and get their own id back.
            peer.send(255, "0300010001");
            assertThat(peer.receive()).isEqualTo("030200ff");
            peer.send(0, "0300010001");
            assertThat(peer.receive()).isEqualTo("030200ff");
        }
    }

    @Test
    @Requirement({"REQ-PDU-006", "REQ-PDU-007", "REQ-PDU-008", "REQ-PDU-009", "REQ-TCPC-009", "SEC-DEC-001",
        "SEC-DEC-003", "REQ-MBAP-005"})
    @Tag("security")
    void badRequestsGetTheirExceptionAndNeverReachTheModel() throws Exception {
        int port = start(open(data).writes(RequestPolicy.allowAll()));
        try (Peer peer = new Peer(port)) {
            assertThat(peer.exchange("630000")).isEqualTo("e301");
            assertThat(peer.exchange("41")).isEqualTo("c101");
            assertThat(peer.exchange("2b0d00")).isEqualTo("ab01");
            assertThat(peer.exchange("07")).isEqualTo("8701");
            // A function that the server does not have gets exception 01, whatever its data is.
            assertThat(peer.exchange("0700")).isEqualTo("8701");
            assertThat(peer.exchange("08")).isEqualTo("8801");
            assertThat(peer.exchange("0800010001")).isEqualTo("8801");
            assertThat(peer.exchange("11ff")).isEqualTo("9101");
            assertThat(peer.exchange("0300000000")).isEqualTo("8303");
            assertThat(peer.exchange("030000007e")).isEqualTo("8303");
            assertThat(peer.exchange("0303")).isEqualTo("8303");
            assertThat(peer.exchange("03ffff0002")).isEqualTo("8302");
            assertThat(peer.exchange("0303e80001")).isEqualTo("8302");
            assertThat(peer.exchange("10000000010300ff00")).isEqualTo("9003");
            assertThat(peer.exchange("0500011234")).isEqualTo("8503");
            // FIFO, file records and identification are not in this model.
            assertThat(peer.exchange("180001")).isEqualTo("9801");
            assertThat(peer.exchange("14070600040001" + "0001")).isEqualTo("9401");
            assertThat(peer.exchange("2b0e0100")).isEqualTo("ab01");
            // Another protocol id: no answer, the connection stays.
            byte[] alien = Mbap.encode(9, new UnitId(1), HexFormat.of().parseHex("0300000001"));
            alien[3] = 1;
            peer.write(alien);
            assertThat(peer.exchange("0300000001")).isEqualTo("03020000");
            // A length that cannot be: the server closes.
            peer.write(HexFormat.of().parseHex("00010000ffff01"));
            assertThat(peer.receive()).isEqualTo("closed");
        }
        awaitEvent(DiagnosticEvent.Type.MALFORMED_FRAME);
    }

    @Test
    @Requirement({"REQ-PDU-006", "REQ-PDU-007"})
    void theFunctionIsCheckedBeforeItsData() throws Exception {
        int port = start(open(data).serialLineFunctions(true));
        try (Peer peer = new Peer(port)) {
            // A sub-function that the server does not have, with a wrong length and with a wrong value.
            assertThat(peer.exchange("08001501")).isEqualTo("8801");
            assertThat(peer.exchange("0800150001")).isEqualTo("8801");
            // A sub-function that the server has.
            assertThat(peer.exchange("08000b01")).isEqualTo("8803");
            assertThat(peer.exchange("08000b0001")).isEqualTo("8803");
            assertThat(peer.exchange("08")).isEqualTo("8803");
            assertThat(peer.exchange("0700")).isEqualTo("8703");
        }
    }

    /** A model that answers with what the test needs. */
    private static class Device extends Forwarding {

        Device(ModbusDataModel next) {
            super(next);
        }

        @Override
        public RegisterValues readFifoQueue(RequestContext context, int address) {
            return RegisterValues.of(new int[address]);
        }

        @Override
        public List<RegisterValues> readFileRecords(RequestContext context, List<FileReference> references) {
            List<RegisterValues> result = new ArrayList<>();
            for (FileReference reference : references) {
                result.add(RegisterValues.of(new int[reference.file() == 9 ? 0 : reference.length()]));
            }
            if (references.get(0).file() == 8) {
                result.clear();
            }
            return result;
        }

        @Override
        public void writeFileRecords(RequestContext context, List<FileRecord> records) {
            throw new ModbusDataException(ExceptionCode.SERVER_DEVICE_BUSY);
        }

        @Override
        public RegisterValues readInputRegisters(RequestContext context, int address, int quantity) {
            if (address == 1) {
                return RegisterValues.of();
            }
            throw new IllegalStateException("broken model");
        }

        @Override
        public CoilValues readCoils(RequestContext context, int address, int quantity) {
            return CoilValues.of();
        }

        @Override
        public CoilValues readDiscreteInputs(RequestContext context, int address, int quantity) {
            return CoilValues.of();
        }
    }

    @Test
    @Requirement({"REQ-FILE-003", "REQ-REG-011"})
    @Tag("security")
    void aModelThatFailsGivesException04() throws Exception {
        int port = start(open(new Device(data)).writes(RequestPolicy.allowAll()));
        try (Peer peer = new Peer(port)) {
            assertThat(peer.exchange("0400000001")).isEqualTo("8404");
            assertThat(peer.exchange("0400010001")).isEqualTo("8404");
            assertThat(peer.exchange("0100000001")).isEqualTo("8104");
            assertThat(peer.exchange("0200000001")).isEqualTo("8204");
            assertThat(peer.exchange("180002")).isEqualTo("1800060002" + "00000000");
            assertThat(peer.exchange("180020")).isEqualTo("9803");
            assertThat(peer.exchange("14070600040001" + "0001")).isEqualTo("140403060000");
            assertThat(peer.exchange("14070600090001" + "0001")).isEqualTo("9404");
            assertThat(peer.exchange("14070600080001" + "0001")).isEqualTo("9404");
            assertThat(peer.exchange("150906000400070001" + "06af")).isEqualTo("9506");
        }
        awaitEvent(DiagnosticEvent.Type.MODEL_FAILURE);
    }

    @Test
    @Requirement({"REQ-MEI-004", "REQ-MEI-005", "REQ-MEI-006"})
    void identificationIsSplitWhenItDoesNotFit() throws Exception {
        for (int id : new int[] {0, 1, 2, 3, 0x80}) {
            data.setIdentification(id, DataBytes.of(new byte[100]));
        }
        int port = start(open(data));
        try (Peer peer = new Peer(port)) {
            assertThat(peer.exchange("2b0e0300")).startsWith("2b0e0383ff0202");
            assertThat(peer.exchange("2b0e0302")).startsWith("2b0e0383ff8002");
            assertThat(peer.exchange("2b0e0380")).startsWith("2b0e0383000001");
            assertThat(peer.exchange("2b0e0200")).startsWith("2b0e0283ff0202");
            // An unknown object id restarts at object 0; the basic category holds objects 0 to 2.
            assertThat(peer.exchange("2b0e017f")).startsWith("2b0e0183ff020200");
        }
    }

    @Test
    @Requirement("SEC-AVAIL-001")
    @Tag("security")
    void onlyTheConfiguredUnitsAreServed() throws Exception {
        int port = start(open(data).units(new UnitId(7)).serialLineFunctions(true));
        try (Peer peer = new Peer(port)) {
            assertThat(peer.exchange("0300000001")).isEqualTo("830b");
            peer.send(7, "0300000001");
            assertThat(peer.receive()).isEqualTo("03020000");
            peer.send(7, "07");
            assertThat(peer.receive()).isEqualTo("8701");
        }
    }

    @Test
    @Requirement({"REQ-TCPC-002", "REQ-TCPC-003", "SEC-AVAIL-001"})
    @Tag("security")
    void connectionsAreBounded() throws Exception {
        int port = start(open(data).maxConnections(2, 2).closeIdleAtLimit(false));
        try (Peer first = new Peer(port); Peer second = new Peer(port)) {
            assertThat(first.exchange("0300000001")).isEqualTo("03020000");
            assertThat(second.exchange("0300000001")).isEqualTo("03020000");
            try (Peer third = new Peer(port)) {
                assertThat(third.receive()).isEqualTo("closed");
            }
            assertThat(server.connections()).isEqualTo(2);
        }
        server.close();

        port = start(open(data).maxConnections(2, 2));
        try (Peer first = new Peer(port); Peer second = new Peer(port)) {
            assertThat(second.exchange("0300000001")).isEqualTo("03020000");
            assertThat(first.exchange("0300000001")).isEqualTo("03020000");
            // The connection that was idle longest makes room.
            try (Peer third = new Peer(port)) {
                assertThat(third.exchange("0300000001")).isEqualTo("03020000");
                assertThat(second.receive()).isEqualTo("closed");
                assertThat(first.exchange("0300000001")).isEqualTo("03020000");
            }
        }
        server.close();

        port = start(open(data).maxConnections(5, 1));
        try (Peer first = new Peer(port)) {
            assertThat(first.exchange("0300000001")).isEqualTo("03020000");
            try (Peer again = new Peer(port)) {
                assertThat(again.receive()).isEqualTo("closed");
            }
        }
    }

    @Test
    @Requirement({"SEC-AVAIL-001", "SEC-DEC-002"})
    @Tag("security")
    void slowAndSilentPeersAreDropped() throws Exception {
        int port = start(open(data).idleTimeout(Duration.ofSeconds(1)).receiveTimeout(Duration.ofMillis(200)));
        try (Peer silent = new Peer(port); Peer slow = new Peer(port)) {
            slow.write(new byte[] {0, 1, 0});
            long begin = System.nanoTime();
            assertThat(slow.receive()).isEqualTo("closed");
            assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofMillis(900));
            assertThat(silent.receive()).isEqualTo("closed");
        }
        awaitEvent(DiagnosticEvent.Type.DISCONNECTED);
    }

    @Test
    @Requirement({"REQ-TCPC-013", "SEC-AVAIL-001"})
    @Tag("security")
    void tooManyRequestsGetException06() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ModbusDataModel slow = new Forwarding(data) {
            @Override
            public RegisterValues readHoldingRegisters(RequestContext context, int address, int quantity) {
                if (address == 1) {
                    entered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return super.readHoldingRegisters(context, address, quantity);
            }
        };
        int port = start(open(slow).maxConcurrentRequests(1).maxRequestsPerSecond(3));
        try (Peer first = new Peer(port); Peer second = new Peer(port)) {
            first.send(1, "0300010001");
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(second.exchange("0300000001")).isEqualTo("8306");
            release.countDown();
            assertThat(first.receive()).isEqualTo("03020000");
            assertThat(second.exchange("0300000001")).isEqualTo("03020000");
            assertThat(second.exchange("0300000001")).isEqualTo("03020000");
            assertThat(second.exchange("0300000001")).isEqualTo("8306");
        }
        awaitEvent(DiagnosticEvent.Type.OVERLOAD);
        awaitEvent(DiagnosticEvent.Type.RATE_LIMITED);
    }

    @Test
    void serialFramesOverTcpBehaveLikeASlave() throws Exception {
        int port = start(open(data).serialFramesOverTcp(SerialMode.RTU).units(new UnitId(3)));
        try (Peer gateway = new Peer(port)) {
            gateway.write(RtuFramer.encode(new UnitId(4), HexFormat.of().parseHex("0300000001")));
            gateway.write(RtuFramer.encode(new UnitId(3), HexFormat.of().parseHex("0300000001")));
            byte[] expected = RtuFramer.encode(new UnitId(3), HexFormat.of().parseHex("03020000"));
            assertThat(gateway.socket.getInputStream().readNBytes(expected.length)).isEqualTo(expected);
        }
    }

    private static byte[] rtu(int unit, String pdu) {
        return RtuFramer.encode(new UnitId(unit), HexFormat.of().parseHex(pdu));
    }

    /** Sends one RTU request to unit 3 and checks the answer, byte for byte. */
    private static void exchangeRtu(Peer gateway, String request, String response) throws IOException {
        gateway.write(rtu(3, request));
        byte[] expected = rtu(3, response);
        assertThat(gateway.socket.getInputStream().readNBytes(expected.length)).isEqualTo(expected);
    }

    private ModbusServer.Builder gateway(ModbusDataModel model) {
        return open(model).serialFramesOverTcp(SerialMode.RTU).units(new UnitId(3));
    }

    @Test
    @Tag("security")
    @Requirement("SEC-AVAIL-001")
    void serialFramesOverTcpKeepTheRateLimit() throws Exception {
        int port = start(gateway(data).maxRequestsPerSecond(1));
        try (Peer gateway = new Peer(port)) {
            exchangeRtu(gateway, "0300000001", "03020000");
            exchangeRtu(gateway, "0300000001", "8306");
        }
        awaitEvent(DiagnosticEvent.Type.RATE_LIMITED);
    }

    @Test
    @Tag("security")
    @Requirement("SEC-AVAIL-001")
    void serialFramesOverTcpKeepTheLimitOfConcurrentRequests() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        int port = start(gateway(blockingAt(1, entered, release)).maxConcurrentRequests(1));
        try (Peer first = new Peer(port); Peer second = new Peer(port)) {
            first.write(rtu(3, "0300010001"));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            exchangeRtu(second, "0300000001", "8306");
            release.countDown();
        }
        awaitEvent(DiagnosticEvent.Type.OVERLOAD);
    }

    @Test
    @Tag("security")
    @Requirement("SEC-AVAIL-001")
    void anActiveSerialSessionIsNotTheOneThatIsEvicted() throws Exception {
        int port = start(gateway(data).maxConnections(2, 2));
        try (Peer older = new Peer(port)) {
            exchangeRtu(older, "0300000001", "03020000");
            try (Peer idle = new Peer(port)) {
                exchangeRtu(idle, "0300000001", "03020000");
                exchangeRtu(older, "0300000001", "03020000");
                try (Peer newcomer = new Peer(port)) {
                    exchangeRtu(newcomer, "0300000001", "03020000");
                    exchangeRtu(older, "0300000001", "03020000");
                    assertThat(idle.socket.getInputStream().read()).isEqualTo(-1);
                }
            }
        }
    }

    @Test
    void serialFramesOverTcpUseTheFrameSilenceOfTheBuilder() throws Exception {
        int port = start(gateway(data).frameSilence(Duration.ofSeconds(2)));
        try (Peer gateway = new Peer(port)) {
            byte[] request = rtu(3, "0300000001");
            gateway.write(java.util.Arrays.copyOfRange(request, 0, 3));
            Thread.sleep(400);
            gateway.write(java.util.Arrays.copyOfRange(request, 3, request.length));
            byte[] expected = rtu(3, "03020000");
            assertThat(gateway.socket.getInputStream().readNBytes(expected.length)).isEqualTo(expected);
        }
    }

    @Test
    void aBadFrameCountsOnceInTheCommunicationErrorCounter() throws Exception {
        int port = start(gateway(data));
        byte[] bad = rtu(3, "0300000001");
        bad[bad.length - 1] ^= 1;
        try (Peer first = new Peer(port); Peer open = new Peer(port)) {
            exchangeRtu(open, "08000c0000", "08000c0000");
            first.write(bad);
            Thread.sleep(400);
            exchangeRtu(first, "08000c0000", "08000c0001");
            exchangeRtu(open, "08000c0000", "08000c0001");
            try (Peer later = new Peer(port)) {
                Thread.sleep(300);
                exchangeRtu(later, "08000c0000", "08000c0001");
            }
        }
    }

    @Test
    @Tag("security")
    @Requirement("SEC-WRITE-001")
    void function23NeedsTheReadPolicyForTheRangeThatItReads() throws Exception {
        List<RequestContext> written = new CopyOnWriteArrayList<>();
        int port = start(open(data)
                .reads(c -> c.address() >= 100)
                .writes(c -> written.add(c)));
        try (Peer peer = new Peer(port)) {
            // Reads register 0, which the read policy protects, and writes register 100.
            assertThat(peer.exchange("17000000010064000102" + "0001")).isEqualTo("9701");
            assertThat(peer.exchange("17006500010064000102" + "0007")).isEqualTo("17020000");
        }
        assertThat(written).extracting(RequestContext::address).containsExactly(100);
    }

    private ModbusDataModel blockingAt(int blocked, CountDownLatch entered, CountDownLatch release) {
        return new Forwarding(data) {
            @Override
            public RegisterValues readHoldingRegisters(RequestContext context, int address, int quantity) {
                if (address == blocked) {
                    entered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return super.readHoldingRegisters(context, address, quantity);
            }
        };
    }

    @Test
    void theLifeOfAServer() throws Exception {
        server = open(data).build();
        assertThatIllegalStateException().isThrownBy(() -> server.port());
        assertThat(server.connections()).isZero();
        server.start();
        assertThatIllegalStateException().isThrownBy(() -> server.start());
        int port = server.port();
        ModbusServer second = ModbusServer
                .tcp(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), data).build();
        org.assertj.core.api.Assertions.assertThatThrownBy(second::start).isInstanceOf(IOException.class);
        second.close();
        try (Peer peer = new Peer(port)) {
            assertThat(peer.exchange("0300000001")).isEqualTo("03020000");
            server.close();
            assertThat(peer.receive()).isEqualTo("closed");
        }
        server.close();
        assertThatIllegalStateException().isThrownBy(() -> server.start());
        assertThatIllegalStateException().isThrownBy(() -> server.port());
    }

    @Test
    @Requirement({"REQ-TCPC-001", "SEC-NET-001"})
    void theUsualPortIsTheDefaultAndCanChange() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        assertThat(ModbusServer.tcp(loopback, data).address().getPort()).isEqualTo(502);
        assertThat(ModbusServer.tcp(loopback, data)
                .tls(com.monindo.protocol.modbus.support.TestPki.server()).address().getPort()).isEqualTo(802);
        assertThat(ModbusServer.tcp(new InetSocketAddress(loopback, 1502), data)
                .tls(com.monindo.protocol.modbus.support.TestPki.server()).address().getPort()).isEqualTo(1502);
    }

    @Test
    void settingsAreChecked() {
        ModbusServer.Builder builder = open(data);
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxConnections(0, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxConnections(2, 3));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxConcurrentRequests(0));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxRequestsPerSecond(0));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.idleTimeout(Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.writeTimeout(Duration.ofHours(25)));
        builder.reopenDelay(Duration.ofSeconds(1)).frameSilence(Duration.ofSeconds(1))
                .asciiCharacterTimeout(Duration.ofSeconds(1));
        assertThatIllegalStateException().isThrownBy(() -> open(data).serialFramesOverTcp(SerialMode.RTU).build());
        assertThatIllegalStateException().isThrownBy(
                () -> open(data).serialFramesOverTcp(SerialMode.RTU).units(new UnitId(255)).build());
        assertThatIllegalArgumentException().isThrownBy(() -> new InMemoryDataModel(0));
        assertThatIllegalArgumentException().isThrownBy(() -> data.setIdentification(256, DataBytes.of()));
    }
}
