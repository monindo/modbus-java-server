package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.UnitId;
import java.net.InetAddress;
import java.util.Objects;
import java.util.Optional;

/**
 * Who asks for what: the request that a policy decides on, and that the data model serves.
 *
 * <p>Function 23 reads one range and writes another. The read policy gets a context with the range that is read.
 * The write policy and the data model get one with the range that is written. For a function without an address,
 * such as 07 or 17, the address is -1 and the quantity is 0.
 *
 * @param peer     the IP address of the client, empty on a serial line
 * @param unit     the unit that the request names
 * @param function the function code
 * @param address  the first item that the request changes, or else reads; see above for function 23; -1 if the
 *                 function has none
 * @param quantity the number of those items, 0 if the function has none
 * @param role     the role in the client certificate, empty without TLS or without a role
 */
public record RequestContext(Optional<InetAddress> peer, UnitId unit, FunctionCode function, int address,
        int quantity, Optional<String> role) {

    /**
     * Creates a context.
     *
     * @param peer     the client
     * @param unit     the unit
     * @param function the function
     * @param address  the address
     * @param quantity the quantity
     * @param role     the role
     * @throws NullPointerException if an argument is {@code null}
     */
    public RequestContext {
        Objects.requireNonNull(peer, "peer");
        Objects.requireNonNull(unit, "unit");
        Objects.requireNonNull(function, "function");
        Objects.requireNonNull(role, "role");
    }
}
