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
 * The data that a server serves: the four tables of a Modbus device, and the optional functions. The application
 * implements it; {@link InMemoryDataModel} is a ready implementation for simulations and tests.
 *
 * {@snippet class=JavadocSnippetsTest region=data-model}
 *
 * <h2>What the server does before a call</h2>
 * The server checks the format and the values of each request, and the policies of the builder, before it calls the
 * model. A method gets an address and a quantity that the function permits, and a range that ends at address 65535
 * at the latest. The model decides which addresses exist.
 *
 * <h2>Answers and refusals</h2>
 * <ul>
 *   <li>A read returns exactly the requested number of items.</li>
 *   <li>To refuse a request, throw a {@link ModbusDataException} with the exception code to answer, for example
 *       {@link ExceptionCode#ILLEGAL_DATA_ADDRESS} for an address that does not exist.</li>
 *   <li>Any other exception gives the client exception 04 (server device failure), and the event
 *       {@code MODEL_FAILURE}.</li>
 *   <li>A method with a default answers exception 01 (illegal function) unless the model replaces it.</li>
 * </ul>
 *
 * <h2>Threads</h2>
 * The server calls the model on the thread of each connection, so several connections can call it at the same time:
 * the model must be thread-safe. Keep each call short, because a slow call delays the next requests of its
 * connection.
 */
public interface ModbusDataModel {

    /**
     * Reads coils (function 01).
     *
     * @param context  the request
     * @param address  the address of the first coil
     * @param quantity the number of coils, 1 to 2000
     * @return exactly {@code quantity} coil states
     * @throws ModbusDataException to answer with an exception code
     */
    CoilValues readCoils(RequestContext context, int address, int quantity);

    /**
     * Reads discrete inputs (function 02).
     *
     * @param context  the request
     * @param address  the address of the first input
     * @param quantity the number of inputs, 1 to 2000
     * @return exactly {@code quantity} input states
     * @throws ModbusDataException to answer with an exception code
     */
    CoilValues readDiscreteInputs(RequestContext context, int address, int quantity);

    /**
     * Reads holding registers (function 03, and the read part of function 23 by default).
     *
     * @param context  the request
     * @param address  the address of the first register
     * @param quantity the number of registers, 1 to 125
     * @return exactly {@code quantity} registers
     * @throws ModbusDataException to answer with an exception code
     */
    RegisterValues readHoldingRegisters(RequestContext context, int address, int quantity);

    /**
     * Reads input registers (function 04).
     *
     * @param context  the request
     * @param address  the address of the first register
     * @param quantity the number of registers, 1 to 125
     * @return exactly {@code quantity} registers
     * @throws ModbusDataException to answer with an exception code
     */
    RegisterValues readInputRegisters(RequestContext context, int address, int quantity);

    /**
     * Writes coils (functions 05 and 15). Refuse the whole write if one address does not exist: write nothing, then
     * throw. The server calls it only for a write that the write policy permits.
     *
     * @param context the request
     * @param address the address of the first coil
     * @param values  the states, 1 to 1968
     * @throws ModbusDataException to answer with an exception code
     */
    void writeCoils(RequestContext context, int address, CoilValues values);

    /**
     * Writes holding registers (functions 06 and 16, and by default 22 and 23). Refuse the whole write if one
     * address does not exist: write nothing, then throw. The server calls it only for a write that the write policy
     * permits.
     *
     * @param context the request
     * @param address the address of the first register
     * @param values  the values, 1 to 123
     * @throws ModbusDataException to answer with an exception code
     */
    void writeRegisters(RequestContext context, int address, RegisterValues values);

    /**
     * Changes bits of one holding register (function 22): the result is
     * {@code (current AND andMask) OR (orMask AND NOT andMask)}. The default reads the register, then writes it. This
     * is not atomic: replace the default if other writers exist.
     *
     * @param context the request
     * @param address the address of the register
     * @param andMask the bits to keep, 0 to 65535
     * @param orMask  the bits to set where {@code andMask} is 0, 0 to 65535
     * @throws ModbusDataException to answer with an exception code
     */
    default void maskWriteRegister(RequestContext context, int address, int andMask, int orMask) {
        int current = readHoldingRegisters(context, address, 1).get(0);
        writeRegisters(context, address, RegisterValues.of((current & andMask | orMask & ~andMask) & 0xFFFF));
    }

    /**
     * Writes holding registers, then reads holding registers (function 23). The default calls
     * {@link #writeRegisters} then {@link #readHoldingRegisters}. This is not atomic: replace the default if other
     * writers exist.
     *
     * @param context      the request
     * @param readAddress  the address of the first register to read
     * @param readQuantity the number of registers to read, 1 to 125
     * @param writeAddress the address of the first register to write
     * @param values       the values to write, 1 to 121
     * @return exactly {@code readQuantity} registers, read after the write
     * @throws ModbusDataException to answer with an exception code
     */
    default RegisterValues readWriteRegisters(RequestContext context, int readAddress, int readQuantity,
            int writeAddress, RegisterValues values) {
        writeRegisters(context, writeAddress, values);
        return readHoldingRegisters(context, readAddress, readQuantity);
    }

    /**
     * Reads a first-in-first-out queue of registers (function 24), without removing the items. The default answers
     * exception 01.
     *
     * @param context the request
     * @param address the address of the FIFO pointer register
     * @return the queued registers; more than 31 give exception 03 (illegal data value)
     * @throws ModbusDataException to answer with an exception code
     */
    default RegisterValues readFifoQueue(RequestContext context, int address) {
        throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
    }

    /**
     * Reads ranges of file records (function 20). The default answers exception 01.
     *
     * @param context    the request
     * @param references the ranges
     * @return the content of each range, in the order of {@code references}, with the length of its range
     * @throws ModbusDataException to answer with an exception code
     */
    default List<RegisterValues> readFileRecords(RequestContext context, List<FileReference> references) {
        throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
    }

    /**
     * Writes ranges of file records (function 21). The default answers exception 01. The server calls it only for a
     * write that the write policy permits.
     *
     * @param context the request
     * @param records the ranges with their content
     * @throws ModbusDataException to answer with an exception code
     */
    default void writeFileRecords(RequestContext context, List<FileRecord> records) {
        throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
    }

    /**
     * Gives the identification objects for function 43 / 14. The server selects the objects that a request asks
     * for, and splits a long answer. The default gives an empty map: the device has no identification, and the
     * server answers exception 01.
     *
     * @param context the request
     * @return the values by object id; a device with an identification gives at least objects 0, 1 and 2: the
     *         vendor name, the product code and the revision, in ASCII
     */
    default SortedMap<Integer, DataBytes> deviceIdentification(RequestContext context) {
        return new TreeMap<>();
    }

    /**
     * Gives the eight exception status outputs for function 07, a serial line function. The default answers
     * exception 01.
     *
     * @param context the request
     * @return the status bits, 0 to 255
     * @throws ModbusDataException to answer with an exception code
     */
    default int exceptionStatus(RequestContext context) {
        throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
    }

    /**
     * Gives the data of function 17, a serial line function: the server identifier, the run indicator status and
     * other data of the device. The default answers exception 01.
     *
     * @param context the request
     * @return the bytes of the answer after the byte count
     * @throws ModbusDataException to answer with an exception code
     */
    default DataBytes serverId(RequestContext context) {
        throw new ModbusDataException(ExceptionCode.ILLEGAL_FUNCTION);
    }
}
