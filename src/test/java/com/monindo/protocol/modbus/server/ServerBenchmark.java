package com.monindo.protocol.modbus.server;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;

/** Round trips of reads of 100 registers over loopback. It is not a test: run its main method. */
public final class ServerBenchmark {

    private static final int REQUESTS = 50_000;

    private ServerBenchmark() {
    }

    public static void main(String[] args) throws Exception {
        try (ModbusServer server = ModbusServer
                .tcp(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new InMemoryDataModel(1000))
                .connections(ConnectionPolicy.allowAll()).maxRequestsPerSecond(1_000_000).build()) {
            server.start();
            for (int round = 0; round < 3; round++) {
                long[] times = new long[REQUESTS];
                try (Peer peer = new Peer(server.port())) {
                    peer.socket.setTcpNoDelay(true);
                    long begin = System.nanoTime();
                    for (int i = 0; i < REQUESTS; i++) {
                        long start = System.nanoTime();
                        peer.exchange("0300000064");
                        times[i] = System.nanoTime() - start;
                    }
                    long total = System.nanoTime() - begin;
                    Arrays.sort(times);
                    System.out.println("one connection, one in flight: " + REQUESTS * 1_000_000_000L / total
                            + " requests/s, median " + times[REQUESTS / 2] / 1000 + " us, 99th percentile "
                            + times[REQUESTS * 99 / 100] / 1000 + " us");
                }
            }
        }
    }
}
