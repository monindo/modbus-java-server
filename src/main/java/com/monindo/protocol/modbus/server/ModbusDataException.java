package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.ModbusException;
import java.util.Objects;

/** A data model throws this to make the server answer with an exception code. */
public final class ModbusDataException extends ModbusException {

    private static final long serialVersionUID = 1L;

    private final int code;

    /**
     * Creates the failure.
     *
     * @param code the exception code to answer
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
