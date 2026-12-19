package com.monindo.protocol.modbus.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.anomaly.AnomalyLog;
import com.monindo.protocol.modbus.anomaly.AnomalyReplay;
import com.monindo.protocol.modbus.anomaly.AnomalyReport;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.codec.RtuFramer;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.support.PipeChannel;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** With {@code anomalyReports(true)}, each refused request gives one report line that replays to the same refusal. */
@Timeout(60)
@Tag("security")
@Requirement("SEC-LOG-002")
class ServerAnomalyReportTest {

    private final InMemoryDataModel data = new InMemoryDataModel(100);
    private final List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
    private ModbusServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.close();
        }
    }

    private int start(boolean reports, ServerTolerance... flags) throws Exception {
        server = ModbusServer.tcp(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), data)
                .connections(ConnectionPolicy.allowAll()).listener(events::add).tolerate(flags)
                .anomalyReports(reports).build();
        server.start();
        return server.port();
    }

    private static byte[] hex(String text) {
        return HexFormat.of().parseHex(text.replace(" ", ""));
    }

    private String detail(DiagnosticEvent.Type type, int index) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            List<DiagnosticEvent> found = events.stream().filter(e -> e.type() == type).toList();
            if (found.size() > index) {
                return found.get(index).detail();
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no event " + type + " in " + events);
    }

    @Test
    void aRequestThatDoesNotDecodeIsReportedAndStillAnswered() throws Exception {
        int port = start(true);
        try (AnomalyLog log = AnomalyLog.capture(); Peer peer = new Peer(port)) {
            assertThat(peer.exchange("10 0000 0002 03 000100".replace(" ", ""))).isEqualTo("9003");
            AnomalyReport report = log.report(0);
            assertThat(detail(DiagnosticEvent.Type.MALFORMED_FRAME, 0)).endsWith("(report " + report.id() + ")");
            assertThat(log.line(0)).contains("https://github.com/monindo/modbus-java-server/issues/new?",
                    "\"peer\":{\"address\":\"192.0.2.10\"}").doesNotContain("127.0.0.1");
            assertThat(report.role()).isEqualTo("server");
            assertThat(report.transport()).isEqualTo("tcp");
            assertThat(report.frames()).hasSize(1);
            assertThat(report.frameAtFault().octets()).isEqualTo(hex("10 0000 0002 03 000100"));
            assertThat(report.event().unit()).hasValue(1);
            assertThat(report.signature()).startsWith("pdu/MALFORMED_FRAME/write-multiple-registers/");
            assertThat(AnomalyReplay.replay(report)).isInstanceOf(AnomalyReplay.Outcome.Refused.class)
                    .extracting(AnomalyReplay.Outcome::stage).isEqualTo("pdu");
            // Padding: the report names the tolerance, and the replay agrees with it.
            assertThat(peer.exchange("0300000001" + "00")).isEqualTo("8303");
            AnomalyReport padded = log.report(1);
            assertThat(padded.event().reason()).contains("TRAILING_BYTES");
            assertThat(detail(DiagnosticEvent.Type.MALFORMED_FRAME, 1))
                    .contains("(report " + padded.id() + ") [refused by strict mode");
            assertThat(AnomalyReplay.replay(padded)).isInstanceOf(AnomalyReplay.Outcome.Refused.class);
        }
    }

    @Test
    void mbapFaultsAreReportedWithTheUnitOrItsHeader() throws Exception {
        int port = start(true);
        try (AnomalyLog log = AnomalyLog.capture(); Peer peer = new Peer(port)) {
            byte[] alien = Mbap.encode(9, new UnitId(1), hex("0300000001"));
            alien[3] = 1;
            peer.write(alien);
            assertThat(peer.exchange("0300000001")).isEqualTo("03020000");
            AnomalyReport protocol = log.report(0);
            assertThat(protocol.frameAtFault().octets()).isEqualTo(alien);
            assertThat(AnomalyReplay.describe(AnomalyReplay.replay(protocol)))
                    .isEqualTo("refused at stage mbap: protocol id is not 0");
            peer.write(hex("00010000ffff01"));
            assertThat(peer.receive()).isEqualTo("closed");
            AnomalyReport header = log.report(1);
            assertThat(header.signature()).startsWith("mbap/MALFORMED_FRAME/-/");
            assertThat(header.frameAtFault().octets()).isEqualTo(hex("00010000ffff01"));
            assertThat(AnomalyReplay.describe(AnomalyReplay.replay(header))).startsWith("refused at stage mbap");
        }
    }

    @Test
    void reportsAreOffByDefault() throws Exception {
        int port = start(false);
        try (AnomalyLog log = AnomalyLog.capture(); Peer peer = new Peer(port)) {
            assertThat(peer.exchange("100000000203000100")).isEqualTo("9003");
            assertThat(detail(DiagnosticEvent.Type.MALFORMED_FRAME, 0)).doesNotContain("(report");
            Thread.sleep(100);
            assertThat(log.lines()).isEmpty();
        }
    }

    @Test
    void aSerialLineIsReportedWithoutAnAddress() throws Exception {
        PipeChannel[] line = PipeChannel.pair();
        UnitId slave = new UnitId(5);
        server = ModbusServer.serial(() -> line[0], SerialMode.RTU, SerialSettings.DEFAULT, slave, data)
                .anomalyReports(true).reopenDelay(Duration.ofMillis(20)).build();
        server.start();
        try (AnomalyLog log = AnomalyLog.capture()) {
            line[1].write(RtuFramer.encode(slave, hex("10 0000 0002 03 000100")));
            AnomalyReport report = log.report(0);
            assertThat(report.transport()).isEqualTo("rtu");
            assertThat(report.event().unit()).hasValue(5);
            assertThat(log.line(0)).contains("\"address\":\"serial\"");
            assertThat(AnomalyReplay.replay(report).stage()).isEqualTo("pdu");
        }
    }
}
