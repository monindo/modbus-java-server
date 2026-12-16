package com.monindo.protocol.modbus.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.AsciiFramer;
import com.monindo.protocol.modbus.codec.RtuFramer;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.support.PipeChannel;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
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
        assertThat(exchange("0800150000")).startsWith("88");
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
}
