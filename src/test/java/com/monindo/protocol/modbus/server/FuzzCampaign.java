package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.AsciiFramer;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.codec.RtuFramer;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.support.Campaign;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Long fuzz run of real servers: Modbus TCP, strict and tolerant, and RTU and ASCII frames over TCP. Writes stay
 * denied: no write may reach the data. Each server must keep answering a good client. It is not part of the build:
 * run it with {@code -Dtest=FuzzCampaign}.
 */
@Tag("campaign")
class FuzzCampaign {

    private static final String[] REQUESTS = {"0100000010", "0200000010", "030000007d", "040000007d", "0500010000",
        "060001abcd", "07", "0800001234", "0b", "0c", "0f0000000a02ff01", "100000000204000a0102", "11",
        "140706000100000002", "15090600010000000100ff", "16000100f20025", "1700000002000000010200ff", "180000",
        "2b0e0100"};

    private final AtomicLong writes = new AtomicLong();

    @Test
    void hostileClients() throws Exception {
        Logger.getLogger("com.monindo.protocol.modbus").setLevel(Level.OFF);
        Campaign campaign = new Campaign("server");
        try (ModbusServer strict = server().build();
                ModbusServer tolerant = server().tolerate(ServerTolerance.values()).build();
                ModbusServer rtu = server().serialFramesOverTcp(SerialMode.RTU).units(new UnitId(1)).build();
                ModbusServer ascii = server().serialFramesOverTcp(SerialMode.ASCII).units(new UnitId(1)).build()) {
            ModbusServer[] servers = {strict, tolerant, rtu, ascii};
            for (ModbusServer server : servers) {
                server.start();
            }
            campaign.run((worker, random) -> {
                while (campaign.next()) {
                    int kind = random.nextInt(servers.length);
                    attack(campaign, random, servers[kind].port(), kind);
                    if (random.nextInt(100) == 0) {
                        canary(campaign, strict.port());
                    }
                }
            });
            canary(campaign, strict.port());
            Thread.sleep(1_000);
            for (ModbusServer server : servers) {
                if (server.statistics().count(DiagnosticEvent.Type.MODEL_FAILURE) != 0) {
                    campaign.fail("a session or the model failed", new byte[0]);
                }
            }
            if (writes.get() != 0) {
                campaign.fail(writes.get() + " writes passed a deny-all policy", new byte[0]);
            }
        }
        campaign.finish();
    }

    private ModbusServer.Builder server() {
        InMemoryDataModel data = new InMemoryDataModel(1000);
        ModbusDataModel counted = new Forwarding(data) {
            @Override
            public void writeCoils(RequestContext context, int address, CoilValues values) {
                writes.incrementAndGet();
            }

            @Override
            public void writeRegisters(RequestContext context, int address, RegisterValues values) {
                writes.incrementAndGet();
            }
        };
        return ModbusServer.tcp(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), counted)
                .connections(ConnectionPolicy.allowAll()).maxConnections(1000, 1000)
                .maxRequestsPerSecond(1_000_000).receiveTimeout(Duration.ofSeconds(2));
    }

    /** One connection with a few mutated units. The server may answer or close: nothing is expected. */
    private static void attack(Campaign campaign, Random random, int port, int kind) {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(20);
            for (int i = random.nextInt(20); i >= 0; i--) {
                byte[] pdu = HexFormat.of().parseHex(REQUESTS[random.nextInt(REQUESTS.length)]);
                if (random.nextBoolean()) {
                    pdu = Campaign.mutate(random, pdu);
                }
                pdu = Arrays.copyOf(pdu, Math.max(1, Math.min(pdu.length, 253)));
                UnitId unit = new UnitId(random.nextInt(8) == 0 ? random.nextInt(248) : 1);
                byte[] bytes = switch (kind) {
                    case 2 -> RtuFramer.encode(unit, pdu);
                    case 3 -> AsciiFramer.encode(unit, pdu);
                    default -> Mbap.encode(i, unit, pdu);
                };
                if (random.nextInt(3) == 0) {
                    bytes = Campaign.mutate(random, bytes);
                }
                socket.getOutputStream().write(bytes);
                socket.getOutputStream().flush();
                if (random.nextInt(4) == 0) {
                    socket.getInputStream().read(new byte[1024]);
                }
            }
            campaign.outcome("connection " + kind);
        } catch (IOException closed) {
            campaign.outcome("closed or silent " + kind);
        }
    }

    private static void canary(Campaign campaign, int port) {
        try (Peer peer = new Peer(port)) {
            String answer = peer.exchange("0400000001");
            if (!answer.equals("04020000") && !answer.startsWith("84")) {
                campaign.fail("a good client got " + answer, new byte[0]);
            }
        } catch (IOException | RuntimeException | AssertionError e) {
            campaign.fail("a good client failed: " + e, new byte[0]);
        }
    }
}
