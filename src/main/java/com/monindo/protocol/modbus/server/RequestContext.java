package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.UnitId;
import java.net.InetAddress;
import java.util.Objects;
import java.util.Optional;

/**
 * Who asks for what.
 *
 * @param peer     the address of the client, empty on a serial line
 * @param unit     the unit that the request names
 * @param function the function code
 * @param address  the first item that the request changes, or else reads; -1 if the function has none
 * @param quantity the number of those items, 0 if the function has none
 * @param role     the role in the client certificate, empty without TLS or without a role
 */
public record RequestContext(Optional<InetAddress> peer, UnitId unit, FunctionCode function, int address,
        int quantity, Optional<String> role) {

    /**
     * Validates the content.
     *
     * @param peer     the client
     * @param unit     the unit
     * @param function the function
     * @param address  the address
     * @param quantity the quantity
     * @param role     the role
     */
    public RequestContext {
        Objects.requireNonNull(peer, "peer");
        Objects.requireNonNull(unit, "unit");
        Objects.requireNonNull(function, "function");
        Objects.requireNonNull(role, "role");
    }
}
