package com.monindo.protocol.modbus.server.snippets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.server.ConnectionPolicy;
import com.monindo.protocol.modbus.server.InMemoryDataModel;
import com.monindo.protocol.modbus.server.ModbusDataException;
import com.monindo.protocol.modbus.server.ModbusDataModel;
import com.monindo.protocol.modbus.server.ModbusServer;
import com.monindo.protocol.modbus.server.RequestContext;
import com.monindo.protocol.modbus.server.RequestPolicy;
import com.monindo.protocol.modbus.server.ServerTolerance;
import com.monindo.protocol.modbus.tls.ModbusTls;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The code examples of the Javadoc. The Javadoc shows the regions between {@code @start} and {@code @end}; the
 * assertions after a region check what its comments say. A method without {@code @Test} only has to compile: it
 * needs a documentation address or a serial line.
 */
class JavadocSnippetsTest {

    static ModbusServer quickStart() throws IOException {
        // @start region=quick-start
        InMemoryDataModel data = new InMemoryDataModel(1000);   // 1000 items in each of the four tables
        data.setInputRegister(0, 215);                          // 21.5 with one decimal

        ModbusServer server = ModbusServer.tcp(InetAddress.getByName("192.0.2.10"), data)   // port 502
                .connections(ConnectionPolicy.subnet(InetAddress.getByName("192.0.2.0"), 24))
                .build();                           // no client can write until writes(...) permits it
        server.start();
        // @end
        return server;
    }

    // @start region=data-model
    /** A tank with one input register: its level in millimetres. */
    static final class Tank implements ModbusDataModel {

        private volatile int level;   // set by the thread that reads the sensor

        void level(int millimetres) {
            level = millimetres;
        }

        @Override
        public RegisterValues readInputRegisters(RequestContext context, int address, int quantity) {
            if (address != 0 || quantity != 1) {
                throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_ADDRESS);   // the client gets exception 02
            }
            return RegisterValues.of(level);
        }

        // The tank has no coils, no discrete inputs and no holding registers.
        @Override
        public CoilValues readCoils(RequestContext context, int address, int quantity) {
            throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_ADDRESS);
        }

        @Override
        public CoilValues readDiscreteInputs(RequestContext context, int address, int quantity) {
            throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_ADDRESS);
        }

        @Override
        public RegisterValues readHoldingRegisters(RequestContext context, int address, int quantity) {
            throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_ADDRESS);
        }

        @Override
        public void writeCoils(RequestContext context, int address, CoilValues values) {
            throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_ADDRESS);
        }

        @Override
        public void writeRegisters(RequestContext context, int address, RegisterValues values) {
            throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_ADDRESS);
        }
    }
    // @end

    private static RequestContext request(FunctionCode function, int address, int quantity, String role) {
        return new RequestContext(Optional.of(InetAddress.getLoopbackAddress()), new UnitId(1), function, address,
                quantity, Optional.ofNullable(role));
    }

    @Test
    void dataModel() {
        Tank tank = new Tank();
        tank.level(1234);
        assertThat(tank.readInputRegisters(request(FunctionCode.READ_INPUT_REGISTERS, 0, 1, null), 0, 1).get(0))
                .isEqualTo(1234);
        assertThatThrownBy(() -> tank.readInputRegisters(request(FunctionCode.READ_INPUT_REGISTERS, 1, 1, null), 1, 1))
                .isInstanceOfSatisfying(ModbusDataException.class,
                        e -> assertThat(e.exceptionCode()).isEqualTo(ExceptionCode.ILLEGAL_DATA_ADDRESS));
    }

    @Test
    void writePolicy() {
        // @start region=write-policy
        // Permit writes to holding registers 100 to 109 only.
        RequestPolicy setpoints = context -> context.address() >= 100
                && context.address() + context.quantity() <= 110;
        // @end
        assertThat(setpoints.permits(request(FunctionCode.WRITE_MULTIPLE_REGISTERS, 100, 10, null))).isTrue();
        assertThat(setpoints.permits(request(FunctionCode.WRITE_SINGLE_REGISTER, 109, 1, null))).isTrue();
        assertThat(setpoints.permits(request(FunctionCode.WRITE_MULTIPLE_REGISTERS, 105, 6, null))).isFalse();
        assertThat(setpoints.permits(request(FunctionCode.WRITE_SINGLE_REGISTER, 99, 1, null))).isFalse();
    }

    @Test
    void rolePolicy() {
        // @start region=role-policy
        // TLS clients with the role "Operator" can write registers 100 to 109; no other client can write.
        RequestPolicy operators = RequestPolicy.roles("Operator")
                .and(context -> context.address() >= 100 && context.address() + context.quantity() <= 110);
        // @end
        assertThat(operators.permits(request(FunctionCode.WRITE_SINGLE_REGISTER, 100, 1, "Operator"))).isTrue();
        assertThat(operators.permits(request(FunctionCode.WRITE_SINGLE_REGISTER, 100, 1, "Viewer"))).isFalse();
        assertThat(operators.permits(request(FunctionCode.WRITE_SINGLE_REGISTER, 100, 1, null))).isFalse();
        assertThat(operators.permits(request(FunctionCode.WRITE_SINGLE_REGISTER, 110, 1, "Operator"))).isFalse();
    }

    static ModbusServer tls(ModbusDataModel model, ModbusTls settings) throws IOException {
        // @start region=tls
        ModbusServer server = ModbusServer.tcp(InetAddress.getByName("192.0.2.10"), model)   // port 802 with TLS
                .tls(settings)
                .connections(ConnectionPolicy.allowAll())   // only clients with a trusted certificate get in
                .reads(RequestPolicy.roles("Operator", "Viewer"))
                .writes(RequestPolicy.roles("Operator"))
                .build();
        // @end
        return server;
    }

    static ModbusServer serial(Supplier<SerialChannel> line, ModbusDataModel model) {
        // @start region=serial
        ModbusServer server = ModbusServer.serial(line, SerialMode.RTU, SerialSettings.DEFAULT,
                        new UnitId(17), model)   // slave address 17
                .writes(RequestPolicy.allowAll())
                .build();
        // @end
        return server;
    }

    @Test
    void inMemory() throws IOException {
        // @start region=in-memory
        InMemoryDataModel data = new InMemoryDataModel(100);   // addresses 0 to 99 in each table
        data.setInputRegister(0, 215);
        data.setDiscreteInput(3, true);
        data.setIdentification(0, DataBytes.of("Monindo".getBytes(StandardCharsets.US_ASCII)));   // vendor name

        // Port 0 takes a free port: a test reads it with server.port().
        try (ModbusServer server = ModbusServer.tcp(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), data)
                .connections(ConnectionPolicy.allowAll())
                .build()) {
            server.start();
            int port = server.port();
            // ... connect a client to the loopback address and this port
        }
        // @end
        RequestContext read = request(FunctionCode.READ_INPUT_REGISTERS, 0, 1, null);
        assertThat(data.readInputRegisters(read, 0, 1).get(0)).isEqualTo(215);
        assertThat(data.readDiscreteInputs(read, 3, 1).get(0)).isTrue();
        assertThat(data.deviceIdentification(read)).containsKey(0);
    }

    static ModbusServer tolerate(ModbusDataModel model) throws IOException {
        // @start region=tolerate
        // The log said: "refused by strict mode. To accept it, add .tolerate(ServerTolerance.TRAILING_BYTES)".
        ModbusServer server = ModbusServer.tcp(InetAddress.getByName("192.0.2.10"), model)
                .connections(ConnectionPolicy.allowAll())
                .tolerate(ServerTolerance.TRAILING_BYTES)
                .build();
        // @end
        return server;
    }
}
