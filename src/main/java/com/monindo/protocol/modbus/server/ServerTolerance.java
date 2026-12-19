package com.monindo.protocol.modbus.server;

/**
 * A fault of a client that the server can accept. The server is strict by default: it accepts none of them. Set a
 * tolerance with {@link ModbusServer.Builder#tolerate(ServerTolerance...)} only for a client that has that fault.
 *
 * <p>You do not need to guess the flag. When the server refuses a fault that a tolerance accepts, the log line of the
 * logger {@code com.monindo.protocol.modbus} says {@code refused by strict mode} and gives the flag to add.
 *
 * {@snippet class=JavadocSnippetsTest region=tolerate}
 *
 * <p>Each use is logged and counted as {@code FAULT_TOLERATED}. A tolerance never changes what a policy permits.
 */
public enum ServerTolerance {

    /** Serves a Modbus TCP request whose protocol id is not 0. The response has protocol id 0. */
    PROTOCOL_ID,

    /** Accepts bytes after the end of the request PDU, and ignores them. */
    TRAILING_BYTES
}
