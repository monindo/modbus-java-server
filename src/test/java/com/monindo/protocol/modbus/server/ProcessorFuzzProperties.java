package com.monindo.protocol.modbus.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.transport.Events;
import java.util.Optional;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.Tag;

/** Random and nearly right requests against the whole request handling. */
@Tag("security")
class ProcessorFuzzProperties {

    @Provide
    Arbitrary<byte[]> requests() {
        Arbitrary<Integer> functions = Arbitraries.oneOf(Arbitraries.of(1, 2, 3, 4, 5, 6, 7, 8, 11, 12, 15, 16, 17,
                20, 21, 22, 23, 24, 43), Arbitraries.integers().between(0, 255));
        Arbitrary<byte[]> bodies = Arbitraries.bytes().array(byte[].class).ofMinSize(0).ofMaxSize(252);
        Arbitrary<byte[]> shortBodies = Arbitraries.of((byte) 0, (byte) 1, (byte) 2, (byte) 6, (byte) 14, (byte) 0xFF)
                .array(byte[].class).ofMinSize(0).ofMaxSize(12);
        return Combinators.combine(functions, Arbitraries.oneOf(bodies, shortBodies)).as((function, body) -> {
            byte[] pdu = new byte[body.length + 1];
            pdu[0] = function.byteValue();
            System.arraycopy(body, 0, pdu, 1, body.length);
            return pdu;
        });
    }

    @Property(seed = "20261213", tries = 20_000)
    @Requirement({"SEC-DEC-001", "SEC-DEC-003", "SEC-WRITE-001"})
    void everyRequestGetsItsResponseOrAnException(@ForAll("requests") byte[] pdu, @ForAll boolean broadcast) {
        try (Events events = new Events(null)) {
            InMemoryDataModel data = new InMemoryDataModel(64);
            Processor processor = new Processor(data, RequestPolicy.allowAll(), RequestPolicy.denyAll(),
                    RequestPolicy.denyAll(), true, java.util.Set.of(), events);
            Processor.Source source = new Processor.Source(Optional.empty(), "fuzz", Optional.empty(),
                    new Diagnostics(), delimiter -> { }, "rtu");
            byte[] response = processor.handle(source, new UnitId(1), pdu, broadcast);
            if (broadcast) {
                assertThat(response).isEmpty();
                return;
            }
            assertThat(response).hasSizeBetween(1, 253);
            assertThat(response[0] & 0x7F).isEqualTo(pdu[0] & 0x7F);
            // Nothing was written.
            assertThat(data.readHoldingRegisters(null, 0, 64).toArray()).containsOnly(0);
            assertThat(data.readCoils(null, 0, 64).toArray()).containsOnly(false);
            assertThat(events.statistics().count(com.monindo.protocol.modbus.DiagnosticEvent.Type.MODEL_FAILURE))
                    .isZero();
        }
    }
}
