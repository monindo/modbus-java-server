package com.monindo.protocol.modbus.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.support.LogCapture;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HexFormat;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Each fault is refused by default, with the name of its flag in the log, and accepted with that flag. */
@Timeout(60)
@Tag("security")
class ToleranceTest {

    private static ModbusServer.Builder builder() {
        return ModbusServer.tcp(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new InMemoryDataModel(10))
                .connections(ConnectionPolicy.allowAll());
    }

    @Test
    void bytesAfterARequest() throws IOException {
        for (boolean tolerated : new boolean[] {false, true}) {
            try (LogCapture log = new LogCapture(); ModbusServer server = tolerated
                    ? builder().tolerate(ServerTolerance.TRAILING_BYTES).build() : builder().build()) {
                server.start();
                try (Peer peer = new Peer(server.port())) {
                    assertThat(peer.exchange("03000000010000")).isEqualTo(tolerated ? "03020000" : "8303");
                }
                assertThat(log.lines()).anyMatch(line -> line.contains(
                        tolerated ? "accepted by ServerTolerance.TRAILING_BYTES"
                        : ".tolerate(ServerTolerance.TRAILING_BYTES) to the builder"));
            }
        }
    }

    @Test
    void anotherProtocolId() throws IOException {
        for (boolean tolerated : new boolean[] {false, true}) {
            try (LogCapture log = new LogCapture(); ModbusServer server = tolerated
                    ? builder().tolerate(ServerTolerance.PROTOCOL_ID).build() : builder().build()) {
                server.start();
                try (Peer peer = new Peer(server.port())) {
                    byte[] request = Mbap.encode(9, new UnitId(1), HexFormat.of().parseHex("0300000001"));
                    request[3] = 1;
                    peer.write(request);
                    // A strict server says nothing: the next answer is for the second request.
                    peer.send(1, "0400000001");
                    if (tolerated) {
                        peer.socket.getInputStream().readNBytes(11);
                    }
                    assertThat(peer.receive()).isEqualTo("04020000");
                }
                assertThat(log.lines()).anyMatch(line -> line.contains(
                        tolerated ? "accepted by ServerTolerance.PROTOCOL_ID"
                        : ".tolerate(ServerTolerance.PROTOCOL_ID) to the builder"));
            }
        }
    }

    @Test
    @Requirement("SEC-WRITE-001")
    void aFlagNeverPermitsAWriteAndTheRefusalNamesTheSetting() throws IOException {
        try (LogCapture log = new LogCapture();
                ModbusServer server = builder().tolerate(ServerTolerance.values()).build()) {
            server.start();
            try (Peer peer = new Peer(server.port())) {
                assertThat(peer.exchange("0600000001")).isEqualTo("8601");
            }
            assertThat(server.statistics().count(DiagnosticEvent.Type.REQUEST_DENIED)).isOne();
            assertThat(log.lines()).anyMatch(
                    line -> line.contains("[refused by policy. The builder method .writes(...) decides]"));
        }
    }

    @Test
    void theProtocolIdFlagDoesNotApplyToSerialFrames() {
        assertThatIllegalStateException().isThrownBy(() -> builder().serialFramesOverTcp(SerialMode.RTU)
                .units(new UnitId(1)).tolerate(ServerTolerance.PROTOCOL_ID).build());
    }
}
