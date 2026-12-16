package com.monindo.protocol.modbus.server.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.server.ModbusServer;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.io.IOException;
import java.net.Socket;
import java.time.Duration;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class SimulatorTest {

    private static String exchange(ModbusServer server, String pdu) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", server.port())) {
            socket.getOutputStream().write(Mbap.encode(1, new UnitId(1), HexFormat.of().parseHex(pdu)));
            MbapStream stream = new MbapStream(socket, Duration.ofSeconds(10), Duration.ofSeconds(10));
            return HexFormat.of().formatHex(stream.next().pdu().toByteArray());
        }
    }

    @Test
    void itIsReadOnlyUnlessAsked() throws IOException {
        try (ModbusServer server = Simulator.create(new String[] {"127.0.0.1", "0"})) {
            server.start();
            assertThat(exchange(server, "0600010002")).isEqualTo("8601");
            assertThat(exchange(server, "2b0e0100")).startsWith("2b0e01");
        }
        try (ModbusServer server = Simulator.create(new String[] {"127.0.0.1", "0", "--writable"})) {
            server.start();
            assertThat(exchange(server, "0600010002")).isEqualTo("0600010002");
        }
        assertThatIllegalArgumentException()
                .isThrownBy(() -> Simulator.create(new String[] {"127.0.0.1", "0", "--x"}));
    }
}
