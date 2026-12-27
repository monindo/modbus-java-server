package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.DecodeException;
import com.monindo.protocol.modbus.DeviceIdentification;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.DiagnosticsSubFunction;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.codec.Padding;
import com.monindo.protocol.modbus.codec.PduCodec;
import com.monindo.protocol.modbus.transport.AnomalyReports;
import com.monindo.protocol.modbus.transport.Events;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.function.IntConsumer;

/** Turns a request PDU into a response PDU: validation, policies, then the data model. */
final class Processor {

    private static final int MEI_CANOPEN = 13;
    private static final byte[] NONE = new byte[0];

    private final ModbusDataModel model;
    private final RequestPolicy reads;
    private final RequestPolicy writes;
    private final RequestPolicy diagnosticControl;
    private final boolean serialFunctions;
    private final Events events;
    private final boolean trailingBytes;

    Processor(ModbusDataModel model, RequestPolicy reads, RequestPolicy writes, RequestPolicy diagnosticControl,
            boolean serialFunctions, Set<ServerTolerance> tolerances, Events events) {
        this.model = model;
        this.reads = reads;
        this.writes = writes;
        this.diagnosticControl = diagnosticControl;
        this.serialFunctions = serialFunctions;
        this.events = events;
        this.trailingBytes = tolerances.contains(ServerTolerance.TRAILING_BYTES);
    }

    /**
     * Where a request comes from.
     *
     * @param transport for anomaly reports: {@code tcp}, {@code tls}, {@code rtu} or {@code ascii}
     */
    record Source(Optional<InetAddress> peer, String name, Optional<String> role, Diagnostics diagnostics,
            IntConsumer asciiDelimiter, String transport) {
    }

    /** The evidence of an anomaly in a request: the frame received, and what the source tells of its peer. */
    static AnomalyReports.Evidence evidence(Source source, AnomalyReports.Stage stage, UnitId unit,
            DecodeException.Reason reason, List<String> stack, AnomalyReports.Frame frame) {
        return new AnomalyReports.Evidence(stage, source.transport(),
                AnomalyReports.address(source.peer().map(InetAddress::getHostAddress).orElse(null), -1),
                unit.value(), reason, stack, List.of(frame));
    }

    /**
     * Handles a request.
     *
     * @return the response PDU, empty if this request gets none
     */
    byte[] handle(Source source, UnitId unit, byte[] pdu, boolean broadcast) {
        events.request(unit);
        Diagnostics diagnostics = source.diagnostics();
        // A device in listen-only mode sends nothing, also no exception response.
        boolean silent = broadcast || diagnostics.listenOnly();
        ModbusRequest request;
        byte[] trimmed = Padding.trimRequest(pdu);
        boolean padded = trimmed.length < pdu.length;
        if (padded && trailingBytes) {
            events.tolerated(unit, source.name(), "bytes after the end of the request", ServerTolerance.TRAILING_BYTES);
        }
        try {
            byte[] used = padded && trailingBytes ? trimmed : pdu;
            request = events.decoding(() -> PduCodec.decodeRequest(used), unit, source.name(), e -> evidence(
                    source, AnomalyReports.Stage.PDU, unit, null, AnomalyReports.libraryFrames(e),
                    new AnomalyReports.Frame(true, false, pdu)));
        } catch (DecodeException e) {
            boolean paddingIsTheFault = padded && !trailingBytes && decodes(trimmed);
            events.anomaly(DiagnosticEvent.Type.MALFORMED_FRAME, unit, source.name(), e.getMessage(),
                    paddingIsTheFault ? ServerTolerance.TRAILING_BYTES : null, () -> evidence(source,
                            AnomalyReports.Stage.PDU, unit, e.reason(), List.of(),
                            new AnomalyReports.Frame(true, false, pdu)));
            return refuse(source, unit, pdu, notServed(pdu) ? ExceptionCode.ILLEGAL_FUNCTION
                    : e.exceptionCode().orElse(ExceptionCode.ILLEGAL_DATA_VALUE), silent);
        }
        if (diagnostics.listenOnly() && !(request instanceof ModbusRequest.Diagnostics d
                && d.subFunction() == DiagnosticsSubFunction.RESTART_COMMUNICATIONS)) {
            diagnostics.handled(0, false, false);
            return NONE;
        }
        if (request instanceof ModbusRequest.Raw
                || request instanceof ModbusRequest.EncapsulatedInterface e && e.meiType() != MEI_CANOPEN
                || !serialFunctions && serialOnly(request.functionCode())) {
            return refuse(source, unit, pdu, ExceptionCode.ILLEGAL_FUNCTION, silent);
        }
        try {
            RequestContext context = context(source, unit, request);
            Access access = access(request);
            if (!permitted(context, request, access)) {
                events.emit(DiagnosticEvent.Type.REQUEST_DENIED, unit, source.name(),
                        "function " + request.functionCode().value() + " to unit " + unit.value() + " [refused by policy. "
                                + "The builder method " + access.decidedBy + " decides]");
                return refuse(source, unit, pdu, ExceptionCode.ILLEGAL_FUNCTION, silent);
            }
            ModbusResponse response = execute(source, context, request);
            if (response == null) {
                return NONE;
            }
            events.success(unit);
            diagnostics.handled(0, !broadcast,
                    !(request instanceof ModbusRequest.GetCommEventCounter
                            || request instanceof ModbusRequest.GetCommEventLog));
            return broadcast ? NONE : PduCodec.encode(response);
        } catch (ModbusDataException e) {
            return refuse(source, unit, pdu, e.exceptionCode(), silent);
        } catch (RuntimeException e) {
            events.emit(DiagnosticEvent.Type.MODEL_FAILURE, unit, source.name(),
                    "function " + request.functionCode().value() + ": " + e.getClass().getName());
            return refuse(source, unit, pdu, ExceptionCode.SERVER_DEVICE_FAILURE, silent);
        }
    }

    /**
     * Tells if the server does not have the function of a request that does not decode. The function code is checked
     * before the data: such a request gets exception 01, not the exception code of its data.
     */
    private boolean notServed(byte[] pdu) {
        int function = pdu.length == 0 ? 0 : pdu[0] & 0xFF;
        if (function < 1 || function > 127) {
            return false;
        }
        if (serialOnly(new FunctionCode(function))) {
            return !serialFunctions || function == FunctionCode.DIAGNOSTICS.value() && pdu.length >= 3
                    && !diagnosticsServed((pdu[1] & 0xFF) << 8 | pdu[2] & 0xFF);
        }
        return false;
    }

    private static boolean serialOnly(FunctionCode function) {
        return function.definition().map(FunctionCode.Definition::serialOnly).orElse(false);
    }

    /** The sub-functions of function 08 that the server has. */
    private static boolean diagnosticsServed(int subFunction) {
        return subFunction <= DiagnosticsSubFunction.FORCE_LISTEN_ONLY
                || subFunction >= DiagnosticsSubFunction.CLEAR_COUNTERS
                && subFunction <= DiagnosticsSubFunction.BUS_CHARACTER_OVERRUN_COUNT
                || subFunction == DiagnosticsSubFunction.CLEAR_OVERRUN_COUNTER;
    }

    private static boolean decodes(byte[] pdu) {
        try {
            PduCodec.decodeRequest(pdu);
            return true;
        } catch (DecodeException e) {
            return false;
        }
    }

    /**
     * Refuses a request.
     *
     * @param silent no response goes to the line: the request is a broadcast, or the device is in listen-only mode
     */
    private byte[] refuse(Source source, UnitId unit, byte[] pdu, ExceptionCode code, boolean silent) {
        events.exception(unit, code.value());
        source.diagnostics().handled(code.value(), !silent, false);
        if (silent || pdu.length == 0) {
            return NONE;
        }
        return new byte[] {(byte) (pdu[0] | 0x80), (byte) code.value()};
    }

    /** Which policies decide on a request. */
    private enum Access {
        READS(".reads(...)"),
        WRITES(".writes(...)"),
        READS_AND_WRITES(".reads(...) and .writes(...)"),
        DIAGNOSTIC_CONTROL(".diagnosticControl(...)");

        private final String decidedBy;

        Access(String decidedBy) {
            this.decidedBy = decidedBy;
        }
    }

    private static Access access(ModbusRequest request) {
        return switch (request) {
            case ModbusRequest.WriteSingleCoil r -> Access.WRITES;
            case ModbusRequest.WriteSingleRegister r -> Access.WRITES;
            case ModbusRequest.WriteMultipleCoils r -> Access.WRITES;
            case ModbusRequest.WriteMultipleRegisters r -> Access.WRITES;
            case ModbusRequest.WriteFileRecord r -> Access.WRITES;
            case ModbusRequest.MaskWriteRegister r -> Access.WRITES;
            case ModbusRequest.ReadWriteMultipleRegisters r -> Access.READS_AND_WRITES;
            case ModbusRequest.Diagnostics r when changesState(r.subFunction()) -> Access.DIAGNOSTIC_CONTROL;
            default -> Access.READS;
        };
    }

    private boolean permitted(RequestContext context, ModbusRequest request, Access access) {
        return switch (access) {
            case READS -> reads.permits(context);
            case WRITES -> writes.permits(context);
            case READS_AND_WRITES -> reads.permits(readPart(context, request)) && writes.permits(context);
            case DIAGNOSTIC_CONTROL -> diagnosticControl.permits(context);
        };
    }

    /** The context of function 23 as the read policy sees it: with the range that is read. */
    private static RequestContext readPart(RequestContext context, ModbusRequest request) {
        ModbusRequest.ReadWriteMultipleRegisters r = (ModbusRequest.ReadWriteMultipleRegisters) request;
        return new RequestContext(context.peer(), context.unit(), context.function(), r.readAddress(),
                r.readQuantity(), context.role());
    }

    private static boolean changesState(int subFunction) {
        return subFunction == DiagnosticsSubFunction.RESTART_COMMUNICATIONS
                || subFunction == DiagnosticsSubFunction.CHANGE_ASCII_DELIMITER
                || subFunction == DiagnosticsSubFunction.FORCE_LISTEN_ONLY
                || subFunction == DiagnosticsSubFunction.CLEAR_COUNTERS
                || subFunction == DiagnosticsSubFunction.CLEAR_OVERRUN_COUNTER;
    }

    private static RequestContext context(Source source, UnitId unit, ModbusRequest request) {
        int[] range = switch (request) {
            case ModbusRequest.ReadCoils r -> new int[] {r.address(), r.quantity()};
            case ModbusRequest.ReadDiscreteInputs r -> new int[] {r.address(), r.quantity()};
            case ModbusRequest.ReadHoldingRegisters r -> new int[] {r.address(), r.quantity()};
            case ModbusRequest.ReadInputRegisters r -> new int[] {r.address(), r.quantity()};
            case ModbusRequest.WriteSingleCoil r -> new int[] {r.address(), 1};
            case ModbusRequest.WriteSingleRegister r -> new int[] {r.address(), 1};
            case ModbusRequest.WriteMultipleCoils r -> new int[] {r.address(), r.values().size()};
            case ModbusRequest.WriteMultipleRegisters r -> new int[] {r.address(), r.values().size()};
            case ModbusRequest.MaskWriteRegister r -> new int[] {r.address(), 1};
            case ModbusRequest.ReadWriteMultipleRegisters r ->
                    new int[] {r.writeAddress(), r.writeValues().size()};
            case ModbusRequest.ReadFifoQueue r -> new int[] {r.address(), 1};
            default -> new int[] {-1, 0};
        };
        return new RequestContext(source.peer(), unit, request.functionCode(), range[0], range[1], source.role());
    }

    /** Gives the response, or {@code null} for a sub-function that gets none. */
    private ModbusResponse execute(Source source, RequestContext context, ModbusRequest request) {
        return switch (request) {
            case ModbusRequest.ReadCoils r -> new ModbusResponse.ReadCoils(
                    sized(model.readCoils(context, r.address(), r.quantity()), r.quantity()));
            case ModbusRequest.ReadDiscreteInputs r -> new ModbusResponse.ReadDiscreteInputs(
                    sized(model.readDiscreteInputs(context, r.address(), r.quantity()), r.quantity()));
            case ModbusRequest.ReadHoldingRegisters r -> new ModbusResponse.ReadHoldingRegisters(
                    sized(model.readHoldingRegisters(context, r.address(), r.quantity()), r.quantity()));
            case ModbusRequest.ReadInputRegisters r -> new ModbusResponse.ReadInputRegisters(
                    sized(model.readInputRegisters(context, r.address(), r.quantity()), r.quantity()));
            case ModbusRequest.WriteSingleCoil r -> {
                model.writeCoils(context, r.address(), CoilValues.of(r.on()));
                yield new ModbusResponse.WriteSingleCoil(r.address(), r.on());
            }
            case ModbusRequest.WriteSingleRegister r -> {
                model.writeRegisters(context, r.address(), RegisterValues.of(r.value()));
                yield new ModbusResponse.WriteSingleRegister(r.address(), r.value());
            }
            case ModbusRequest.WriteMultipleCoils r -> {
                model.writeCoils(context, r.address(), r.values());
                yield new ModbusResponse.WriteMultipleCoils(r.address(), r.values().size());
            }
            case ModbusRequest.WriteMultipleRegisters r -> {
                model.writeRegisters(context, r.address(), r.values());
                yield new ModbusResponse.WriteMultipleRegisters(r.address(), r.values().size());
            }
            case ModbusRequest.MaskWriteRegister r -> {
                model.maskWriteRegister(context, r.address(), r.andMask(), r.orMask());
                yield new ModbusResponse.MaskWriteRegister(r.address(), r.andMask(), r.orMask());
            }
            case ModbusRequest.ReadWriteMultipleRegisters r -> new ModbusResponse.ReadWriteMultipleRegisters(
                    sized(model.readWriteRegisters(context, r.readAddress(), r.readQuantity(), r.writeAddress(),
                            r.writeValues()), r.readQuantity()));
            case ModbusRequest.ReadFifoQueue r -> fifo(model.readFifoQueue(context, r.address()));
            case ModbusRequest.ReadFileRecord r -> {
                List<RegisterValues> records = model.readFileRecords(context, r.references());
                if (records.size() != r.references().size()) {
                    throw new IllegalStateException("the model gave another number of records");
                }
                for (int i = 0; i < records.size(); i++) {
                    sized(records.get(i), r.references().get(i).length());
                }
                yield new ModbusResponse.ReadFileRecord(records);
            }
            case ModbusRequest.WriteFileRecord r -> {
                model.writeFileRecords(context, r.groups());
                yield new ModbusResponse.WriteFileRecord(r.groups());
            }
            case ModbusRequest.ReadDeviceIdentification r ->
                    identification(model.deviceIdentification(context), r.accessCode(), r.objectId());
            case ModbusRequest.ReadExceptionStatus r ->
                    new ModbusResponse.ReadExceptionStatus(model.exceptionStatus(context));
            case ModbusRequest.ReportServerId r -> new ModbusResponse.ReportServerId(model.serverId(context));
            case ModbusRequest.GetCommEventCounter r ->
                    new ModbusResponse.GetCommEventCounter(0, source.diagnostics().eventCount());
            case ModbusRequest.GetCommEventLog r -> new ModbusResponse.GetCommEventLog(0,
                    source.diagnostics().eventCount(), source.diagnostics().messageCount(),
                    source.diagnostics().eventLog());
            case ModbusRequest.Diagnostics r -> diagnostics(source, r);
            case ModbusRequest.EncapsulatedInterface r ->
                    throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
            case ModbusRequest.Raw r -> throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
        };
    }

    private ModbusResponse diagnostics(Source source, ModbusRequest.Diagnostics request) {
        Diagnostics diagnostics = source.diagnostics();
        int sub = request.subFunction();
        DataBytes data = request.data();
        ModbusResponse echo = new ModbusResponse.Diagnostics(sub, data);
        if (sub == DiagnosticsSubFunction.RETURN_QUERY_DATA) {
            return echo;
        }
        if (!diagnosticsServed(sub)) {
            // The sub-function is checked before its data.
            throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
        }
        int value = data.get(0) << 8 | data.get(1);
        if (sub == DiagnosticsSubFunction.RESTART_COMMUNICATIONS) {
            requireData(value == 0 || value == 0xFF00);
            boolean silent = diagnostics.listenOnly();
            diagnostics.restart(value == 0xFF00);
            return silent ? null : echo;
        }
        if (sub == DiagnosticsSubFunction.CHANGE_ASCII_DELIMITER) {
            requireData(data.get(1) == 0);
            try {
                source.asciiDelimiter().accept(data.get(0));
            } catch (IllegalArgumentException e) {
                throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_VALUE);
            }
            return echo;
        }
        requireData(value == 0);
        if (sub == DiagnosticsSubFunction.FORCE_LISTEN_ONLY) {
            diagnostics.forceListenOnly();
            return null;
        }
        if (sub == DiagnosticsSubFunction.CLEAR_COUNTERS) {
            diagnostics.clear();
            return echo;
        }
        if (sub == DiagnosticsSubFunction.CLEAR_OVERRUN_COUNTER) {
            return echo;
        }
        // The diagnostic register and the counters.
        int counter = diagnostics.counter(sub);
        return new ModbusResponse.Diagnostics(sub, DataBytes.of((byte) (counter >>> 8), (byte) counter));
    }

    private static void requireData(boolean valid) {
        if (!valid) {
            throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_VALUE);
        }
    }

    private static CoilValues sized(CoilValues values, int quantity) {
        if (values.size() != quantity) {
            throw new IllegalStateException("the model gave another number of items");
        }
        return values;
    }

    private static RegisterValues sized(RegisterValues values, int quantity) {
        if (values.size() != quantity) {
            throw new IllegalStateException("the model gave another number of registers");
        }
        return values;
    }

    private static ModbusResponse fifo(RegisterValues values) {
        if (values.size() > 31) {
            throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_VALUE);
        }
        return new ModbusResponse.ReadFifoQueue(values);
    }

    /** Stream access gives the objects of a category from an object id on; individual access gives one object. */
    private static ModbusResponse identification(SortedMap<Integer, DataBytes> objects, int accessCode,
            int objectId) {
        if (objects.isEmpty()) {
            throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
        }
        int last = objects.lastKey();
        int level = last >= 0x80 ? 3 : objects.tailMap(3).isEmpty() ? 1 : 2;
        int conformity = level | 0x80;
        if (accessCode == 4) {
            DataBytes value = objects.get(objectId);
            if (value == null) {
                throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_ADDRESS);
            }
            return new ModbusResponse.ReadDeviceIdentification(accessCode, new DeviceIdentification(conformity,
                    false, 0, List.of(new DeviceIdentification.DeviceObject(objectId, value))));
        }
        int effective = Math.min(accessCode, level);
        int highest = effective == 1 ? 0x02 : effective == 2 ? 0x7F : 0xFF;
        SortedMap<Integer, DataBytes> category = objects.headMap(highest + 1);
        int start = category.containsKey(objectId) ? objectId : 0;
        List<DeviceIdentification.DeviceObject> selected = new ArrayList<>();
        int size = 7;
        for (Map.Entry<Integer, DataBytes> entry : category.tailMap(start).entrySet()) {
            size += 2 + entry.getValue().length();
            if (size > 253) {
                return new ModbusResponse.ReadDeviceIdentification(accessCode,
                        new DeviceIdentification(conformity, true, entry.getKey(), selected));
            }
            selected.add(new DeviceIdentification.DeviceObject(entry.getKey(), entry.getValue()));
        }
        return new ModbusResponse.ReadDeviceIdentification(accessCode,
                new DeviceIdentification(conformity, false, 0, selected));
    }
}
