package com.monindo.protocol.modbus.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.RegisterValues;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A model that only reads and writes: what the server does with every other function. */
@Timeout(60)
class DataModelDefaultsTest {

    private static final class Registers implements ModbusDataModel {
        final int[] holding = new int[16];

        @Override
        public CoilValues readCoils(RequestContext context, int address, int quantity) {
            return CoilValues.of(new boolean[quantity]);
        }

        @Override
        public CoilValues readDiscreteInputs(RequestContext context, int address, int quantity) {
            return CoilValues.of(new boolean[quantity]);
        }

        @Override
        public RegisterValues readHoldingRegisters(RequestContext context, int address, int quantity) {
            return RegisterValues.of(Arrays.copyOfRange(holding, address, address + quantity));
        }

        @Override
        public RegisterValues readInputRegisters(RequestContext context, int address, int quantity) {
            return RegisterValues.of(new int[quantity]);
        }

        @Override
        public void writeCoils(RequestContext context, int address, CoilValues values) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void writeRegisters(RequestContext context, int address, RegisterValues values) {
            for (int i = 0; i < values.size(); i++) {
                holding[address + i] = values.get(i);
            }
        }
    }

    private static ModbusServer server(ModbusDataModel model) throws IOException {
        ModbusServer server = ModbusServer.tcp(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), model)
                .connections(ConnectionPolicy.allowAll()).writes(RequestPolicy.allowAll()).build();
        server.start();
        return server;
    }

    @Test
    void maskWriteAndReadWriteUseTheReadsAndWritesOfTheModel() throws IOException {
        Registers model = new Registers();
        model.holding[2] = 0x0012;
        try (ModbusServer server = server(model); Peer peer = new Peer(server.port())) {
            assertThat(peer.exchange("16000200f20025")).isEqualTo("16000200f20025");
            assertThat(model.holding[2]).isEqualTo(0x0017);
            // Function 23 writes first, then reads: the answer shows the new value.
            assertThat(peer.exchange("17000300010003000102abcd")).isEqualTo("1702abcd");
        }
    }

    @Test
    void whatTheModelDoesNotOfferIsRefused() throws IOException {
        try (ModbusServer server = server(new Registers()); Peer peer = new Peer(server.port())) {
            assertThat(peer.exchange("180000")).isEqualTo("9801");
            assertThat(peer.exchange("14070600010000" + "0001")).isEqualTo("9401");
            assertThat(peer.exchange("150906000100000001abcd")).isEqualTo("9501");
            assertThat(peer.exchange("2b0e0100")).isEqualTo("ab01");
        }
    }
}
