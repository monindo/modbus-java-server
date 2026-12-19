package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.ModbusException;
import java.util.Objects;

/**
 * A data model throws this to make the server answer with an exception code. Unlike another exception of the model,
 * it is not a failure: the model chose the answer. The statistics count it by exception code.
 *
 * {@snippet :
 * throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_ADDRESS);   // the client gets exception 02
 * }
 */
public final class ModbusDataException extends ModbusException {

    private static final long serialVersionUID = 1L;

    /** The exception code to answer. */
    private final int code;

    /**
     * Creates the failure.
     *
     * @param code the exception code to answer
     * @throws NullPointerException if the code is {@code null}
     */
    public ModbusDataException(ExceptionCode code) {
        super("data model exception " + Objects.requireNonNull(code, "code").value());
        this.code = code.value();
    }

    /**
     * Gives the exception code.
     *
     * @return the code
     */
    public ExceptionCode exceptionCode() {
        return new ExceptionCode(code);
    }
}
