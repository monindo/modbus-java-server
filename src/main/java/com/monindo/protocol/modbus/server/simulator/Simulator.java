package com.monindo.protocol.modbus.server.simulator;

import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.server.ConnectionPolicy;
import com.monindo.protocol.modbus.server.InMemoryDataModel;
import com.monindo.protocol.modbus.server.ModbusServer;
import com.monindo.protocol.modbus.server.RequestPolicy;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;

/**
 * A simulated device on plain Modbus TCP: four zeroed tables of 10000 items. Arguments:
 * {@code [address [port [--writable]]]}. Without arguments it listens on the loopback address, port 1502, read-only.
 */
public final class Simulator {

    private static final int SIZE = 10_000;

    private Simulator() {
    }

    /**
     * Runs the simulator until the process stops.
     *
     * @param args the address, the port and {@code --writable}
     * @throws IOException          if the port cannot be opened
     * @throws InterruptedException if the process is interrupted
     */
    public static void main(String[] args) throws IOException, InterruptedException {
        try (ModbusServer server = create(args)) {
            server.start();
            System.getLogger(Simulator.class.getName()).log(System.Logger.Level.INFO,
                    "simulator listens on port " + server.port());
            new CountDownLatch(1).await();
        }
    }

    static ModbusServer create(String[] args) throws IOException {
        if (args.length > 3 || args.length == 3 && !args[2].equals("--writable")) {
            throw new IllegalArgumentException("usage: [address [port [--writable]]]");
        }
        InetAddress address = args.length > 0 ? InetAddress.getByName(args[0]) : InetAddress.getLoopbackAddress();
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 1502;
        InMemoryDataModel data = new InMemoryDataModel(SIZE);
        data.setIdentification(0, text("monindo"));
        data.setIdentification(1, text("simulator"));
        data.setIdentification(2, text("1"));
        return ModbusServer.tcp(new InetSocketAddress(address, port), data)
                .connections(ConnectionPolicy.allowAll())
                // A test device: clients under test can poll fast.
                .maxRequestsPerSecond(1_000_000)
                .writes(args.length == 3 ? RequestPolicy.allowAll() : RequestPolicy.denyAll())
                .build();
    }

    private static DataBytes text(String value) {
        return DataBytes.of(value.getBytes(StandardCharsets.US_ASCII));
    }
}
