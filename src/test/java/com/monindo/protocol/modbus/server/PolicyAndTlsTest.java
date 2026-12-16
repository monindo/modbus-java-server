package com.monindo.protocol.modbus.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.support.TestPki;
import com.monindo.protocol.modbus.tls.ModbusTls;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
@Tag("security")
class PolicyAndTlsTest {

    private final InMemoryDataModel data = new InMemoryDataModel(100);
    private final List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
    private final List<RequestContext> contexts = new CopyOnWriteArrayList<>();
    private ModbusServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.close();
        }
    }

    private int startSecure() throws Exception {
        server = ModbusServer.tcp(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), data)
                .tls(TestPki.server())
                .connections(ConnectionPolicy.allowAll())
                .reads(context -> {
                    contexts.add(context);
                    return true;
                })
                .writes(RequestPolicy.roles("Operator"))
                .listener(events::add)
                .build();
        server.start();
        return server.port();
    }

    private static Peer secure(int port, ModbusTls tls) throws IOException {
        SSLSocket socket = (SSLSocket) tls.context().getSocketFactory().createSocket("127.0.0.1", port);
        socket.setSSLParameters(tls.parameters(true));
        return new Peer(socket);
    }

    @Test
    @Requirement({"REQ-AUTHZ-001", "REQ-AUTHZ-002", "REQ-AUTHZ-003", "REQ-AUTHZ-005", "REQ-AUTHZ-006",
        "SEC-TLS-002"})
    void theRoleDecidesWhoWrites() throws Exception {
        int port = startSecure();
        try (Peer operator = secure(port, TestPki.client("operator", "Operator"));
                Peer viewer = secure(port, TestPki.client("viewer", "Viewer"));
                Peer nobody = secure(port, TestPki.client("norole", null))) {
            assertThat(operator.exchange("0600010003")).isEqualTo("0600010003");
            assertThat(viewer.exchange("0600010004")).isEqualTo("8601");
            assertThat(nobody.exchange("0600010005")).isEqualTo("8601");
            assertThat(nobody.exchange("0300010001")).isEqualTo("03020003");
        }
        RequestContext context = contexts.get(0);
        assertThat(context.role()).isEmpty();
        assertThat(context.function()).isEqualTo(new FunctionCode(3));
        assertThat(context.address()).isOne();
        assertThat(context.quantity()).isOne();
        assertThat(context.peer()).isPresent();
    }

    @Test
    @Requirement({"SEC-TLS-001", "REQ-SEC-004", "REQ-SEC-005"})
    void noPlainOrUnauthenticatedClientIsServed() throws Exception {
        int port = startSecure();
        try (Peer plain = new Peer(port)) {
            plain.send(1, "0600010003");
            assertThat(plain.receive()).satisfiesAnyOf(r -> assertThat(r).isEqualTo("closed"),
                    r -> assertThat(r).isNotEqualTo("0600010003"));
        } catch (RuntimeException | IOException refused) {
            // The bytes of the TLS alert are not an MBAP unit.
        }
        ModbusTls stranger = TestPki.tls("stranger", "intruder", "Operator", "plant").build();
        try (Peer intruder = secure(port, stranger)) {
            assertThat(intruder.exchange("0600010003")).isEqualTo("closed");
        } catch (IOException refused) {
            // TLS 1.3 reports the refusal on the first read or write.
        }
        for (int i = 0; i < 500 && server.statistics().count(DiagnosticEvent.Type.TLS_HANDSHAKE_FAILED) < 2; i++) {
            Thread.sleep(10);
        }
        assertThat(server.statistics().count(DiagnosticEvent.Type.TLS_HANDSHAKE_FAILED)).isEqualTo(2);
        assertThat(server.statistics().requests()).isZero();
    }

    @Test
    void tlsAndSerialFramesExclude() throws Exception {
        ModbusServer.Builder builder = ModbusServer.tcp(new InetSocketAddress(0), data);
        ModbusTls tls = TestPki.server();
        assertThatIllegalStateException().isThrownBy(() -> builder.tls(tls).serialFramesOverTcp(SerialMode.RTU));
        assertThatIllegalStateException().isThrownBy(() -> ModbusServer.tcp(new InetSocketAddress(0), data)
                .serialFramesOverTcp(SerialMode.RTU).tls(tls));
    }

    @Test
    void connectionPolicies() throws Exception {
        InetAddress inside = InetAddress.getByName("10.1.2.3");
        InetAddress outside = InetAddress.getByName("10.1.3.3");
        assertThat(ConnectionPolicy.denyAll().accepts(inside)).isFalse();
        assertThat(ConnectionPolicy.allowAll().accepts(inside)).isTrue();
        assertThat(ConnectionPolicy.allow(inside).accepts(inside)).isTrue();
        assertThat(ConnectionPolicy.allow(inside).accepts(outside)).isFalse();
        ConnectionPolicy subnet = ConnectionPolicy.subnet(InetAddress.getByName("10.1.2.0"), 24);
        assertThat(subnet.accepts(inside)).isTrue();
        assertThat(subnet.accepts(outside)).isFalse();
        assertThat(subnet.accepts(InetAddress.getByName("::1"))).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() -> ConnectionPolicy.subnet(inside, 33));
        assertThatIllegalArgumentException().isThrownBy(() -> ConnectionPolicy.subnet(inside, -1));
    }

    @Test
    void requestPolicies() {
        RequestContext context = new RequestContext(Optional.empty(), new UnitId(1), new FunctionCode(3), 0, 1,
                Optional.of("Operator"));
        assertThat(RequestPolicy.denyAll().permits(context)).isFalse();
        assertThat(RequestPolicy.allowAll().and(RequestPolicy.roles("Operator")).permits(context)).isTrue();
        assertThat(RequestPolicy.roles("operator").permits(context)).isFalse();
        assertThat(RequestPolicy.denyAll().and(RequestPolicy.allowAll()).permits(context)).isFalse();
    }
}
