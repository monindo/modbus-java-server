package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.FileRecord;
import com.monindo.protocol.modbus.FileReference;
import com.monindo.protocol.modbus.RegisterValues;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The data of a server. The server validates each request before it calls the model, and checks the policies. The
 * model runs on the thread of the connection and can be called by several connections at the same time.
 *
 * <p>To refuse, throw {@link ModbusDataException}, for example with
 * {@link ExceptionCode#ILLEGAL_DATA_ADDRESS} for an address that does not exist. Any other exception gives the
 * client exception 04. A method with a default answers exception 01 unless the model replaces it.
 */
public interface ModbusDataModel {

    /**
     * Reads coils.
     *
     * @param context  the request
     * @param address  the first coil
     * @param quantity the number
     * @return exactly {@code quantity} coils
     */
    CoilValues readCoils(RequestContext context, int address, int quantity);

    /**
     * Reads discrete inputs.
     *
     * @param context  the request
     * @param address  the first input
     * @param quantity the number
     * @return exactly {@code quantity} inputs
     */
    CoilValues readDiscreteInputs(RequestContext context, int address, int quantity);

    /**
     * Reads holding registers.
     *
     * @param context  the request
     * @param address  the first register
     * @param quantity the number
     * @return exactly {@code quantity} registers
     */
    RegisterValues readHoldingRegisters(RequestContext context, int address, int quantity);

    /**
     * Reads input registers.
     *
     * @param context  the request
     * @param address  the first register
     * @param quantity the number
     * @return exactly {@code quantity} registers
     */
    RegisterValues readInputRegisters(RequestContext context, int address, int quantity);

    /**
     * Writes coils. Refuse the whole write if one address does not exist.
     *
     * @param context the request
     * @param address the first coil
     * @param values  the states
     */
    void writeCoils(RequestContext context, int address, CoilValues values);

    /**
     * Writes holding registers. Refuse the whole write if one address does not exist.
     *
     * @param context the request
     * @param address the first register
     * @param values  the values
     */
    void writeRegisters(RequestContext context, int address, RegisterValues values);

    /**
     * Changes bits of a register. The default reads and writes, which is not atomic: replace it if other writers
     * exist.
     *
     * @param context the request
     * @param address the register
     * @param andMask the bits to keep
     * @param orMask  the bits to set where {@code andMask} is zero
     */
    default void maskWriteRegister(RequestContext context, int address, int andMask, int orMask) {
        int current = readHoldingRegisters(context, address, 1).get(0);
        writeRegisters(context, address, RegisterValues.of((current & andMask | orMask & ~andMask) & 0xFFFF));
    }

    /**
     * Writes, then reads (function 23). The default is not atomic.
     *
     * @param context      the request
     * @param readAddress  the first register to read
     * @param readQuantity the number to read
     * @param writeAddress the first register to write
     * @param values       the values to write
     * @return the registers
     */
    default RegisterValues readWriteRegisters(RequestContext context, int readAddress, int readQuantity,
            int writeAddress, RegisterValues values) {
        writeRegisters(context, writeAddress, values);
        return readHoldingRegisters(context, readAddress, readQuantity);
    }

    /**
     * Reads a FIFO queue without removing items. More than 31 items give exception 03.
     *
     * @param context the request
     * @param address the FIFO pointer address
     * @return the queued registers
     */
    default RegisterValues readFifoQueue(RequestContext context, int address) {
        throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
    }

    /**
     * Reads file records.
     *
     * @param context    the request
     * @param references the ranges
     * @return the content of each range, with its length
     */
    default List<RegisterValues> readFileRecords(RequestContext context, List<FileReference> references) {
        throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
    }

    /**
     * Writes file records.
     *
     * @param context the request
     * @param records the ranges with their content
     */
    default void writeFileRecords(RequestContext context, List<FileRecord> records) {
        throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
    }

    /**
     * Gives the identification objects. An empty map means that the device has no identification. A device with
     * identification gives objects 0, 1 and 2.
     *
     * @param context the request
     * @return the values by object id
     */
    default SortedMap<Integer, DataBytes> deviceIdentification(RequestContext context) {
        return new TreeMap<>();
    }

    /**
     * Gives the 8 status bits of function 07.
     *
     * @param context the request
     * @return 0 to 255
     */
    default int exceptionStatus(RequestContext context) {
        throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
    }

    /**
     * Gives the data of function 17: the device identifier, the run indicator and other data.
     *
     * @param context the request
     * @return the bytes
     */
    default DataBytes serverId(RequestContext context) {
        throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
    }
}
