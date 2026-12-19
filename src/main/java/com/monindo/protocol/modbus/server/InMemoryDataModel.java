package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.RegisterValues;
import java.util.Arrays;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * A data model with four tables in memory, for simulations and tests. Each table has the same size and starts at
 * zero. Each operation is atomic, also function 22 and 23. A client can write coils and holding registers, if the
 * write policy permits it; the application sets the discrete inputs and the input registers.
 *
 * {@snippet class=JavadocSnippetsTest region=in-memory}
 *
 * <p>An address outside a table gets exception 02 (illegal data address). The optional functions other than the
 * device identification answer exception 01.
 */
public final class InMemoryDataModel implements ModbusDataModel {

    private final boolean[] coils;
    private final boolean[] discreteInputs;
    private final int[] holdingRegisters;
    private final int[] inputRegisters;
    private final SortedMap<Integer, DataBytes> identification = new TreeMap<>();

    /**
     * Creates the four tables, filled with zeros.
     *
     * @param size the number of items of each table, 1 to 65536: addresses 0 to {@code size - 1}
     * @throws IllegalArgumentException if the size is out of range
     */
    public InMemoryDataModel(int size) {
        if (size < 1 || size > 0x10000) {
            throw new IllegalArgumentException("table size out of range 1-65536: " + size);
        }
        coils = new boolean[size];
        discreteInputs = new boolean[size];
        holdingRegisters = new int[size];
        inputRegisters = new int[size];
    }

    /**
     * Sets one identification object, for function 43 / 14. Set at least objects 0, 1 and 2: the vendor name, the
     * product code and the revision, in ASCII.
     *
     * @param objectId 0 to 255
     * @param value    the value
     * @throws IllegalArgumentException if the object id is out of range
     */
    public synchronized void setIdentification(int objectId, DataBytes value) {
        if (objectId < 0 || objectId > 0xFF) {
            throw new IllegalArgumentException("object id out of range: " + objectId);
        }
        identification.put(objectId, value);
    }

    /**
     * Sets one discrete input.
     *
     * @param address the address of the input, 0 to {@code size - 1}
     * @param on      the new state
     * @throws IndexOutOfBoundsException if the address is not in the table
     */
    public synchronized void setDiscreteInput(int address, boolean on) {
        discreteInputs[address] = on;
    }

    /**
     * Sets one input register.
     *
     * @param address the address of the register, 0 to {@code size - 1}
     * @param value   the new value, 0 to 65535
     * @throws IllegalArgumentException  if the value is out of range
     * @throws IndexOutOfBoundsException if the address is not in the table
     */
    public synchronized void setInputRegister(int address, int value) {
        inputRegisters[address] = RegisterValues.of(value).get(0);
    }

    @Override
    public synchronized CoilValues readCoils(RequestContext context, int address, int quantity) {
        check(address, quantity, coils.length);
        return CoilValues.of(Arrays.copyOfRange(coils, address, address + quantity));
    }

    @Override
    public synchronized CoilValues readDiscreteInputs(RequestContext context, int address, int quantity) {
        check(address, quantity, discreteInputs.length);
        return CoilValues.of(Arrays.copyOfRange(discreteInputs, address, address + quantity));
    }

    @Override
    public synchronized RegisterValues readHoldingRegisters(RequestContext context, int address, int quantity) {
        check(address, quantity, holdingRegisters.length);
        return RegisterValues.of(Arrays.copyOfRange(holdingRegisters, address, address + quantity));
    }

    @Override
    public synchronized RegisterValues readInputRegisters(RequestContext context, int address, int quantity) {
        check(address, quantity, inputRegisters.length);
        return RegisterValues.of(Arrays.copyOfRange(inputRegisters, address, address + quantity));
    }

    @Override
    public synchronized void writeCoils(RequestContext context, int address, CoilValues values) {
        check(address, values.size(), coils.length);
        for (int i = 0; i < values.size(); i++) {
            coils[address + i] = values.get(i);
        }
    }

    @Override
    public synchronized void writeRegisters(RequestContext context, int address, RegisterValues values) {
        check(address, values.size(), holdingRegisters.length);
        for (int i = 0; i < values.size(); i++) {
            holdingRegisters[address + i] = values.get(i);
        }
    }

    @Override
    public synchronized void maskWriteRegister(RequestContext context, int address, int andMask, int orMask) {
        check(address, 1, holdingRegisters.length);
        holdingRegisters[address] = (holdingRegisters[address] & andMask | orMask & ~andMask) & 0xFFFF;
    }

    @Override
    public synchronized RegisterValues readWriteRegisters(RequestContext context, int readAddress, int readQuantity,
            int writeAddress, RegisterValues values) {
        check(readAddress, readQuantity, holdingRegisters.length);
        writeRegisters(context, writeAddress, values);
        return readHoldingRegisters(context, readAddress, readQuantity);
    }

    @Override
    public synchronized SortedMap<Integer, DataBytes> deviceIdentification(RequestContext context) {
        return new TreeMap<>(identification);
    }

    private static void check(int address, int quantity, int size) {
        if (address < 0 || (long) address + quantity > size) {
            throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_ADDRESS);
        }
    }
}
