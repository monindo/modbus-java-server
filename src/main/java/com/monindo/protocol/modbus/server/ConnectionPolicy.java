package com.monindo.protocol.modbus.server;

import java.net.InetAddress;
import java.util.Set;

/** Decides which clients can connect. */
@FunctionalInterface
public interface ConnectionPolicy {

    /**
     * Decides.
     *
     * @param peer the address of the client
     * @return {@code true} to accept it
     */
    boolean accepts(InetAddress peer);

    /**
     * Accepts nobody. It is the default.
     *
     * @return the policy
     */
    static ConnectionPolicy denyAll() {
        return peer -> false;
    }

    /**
     * Accepts every client that can reach the bound address.
     *
     * @return the policy
     */
    static ConnectionPolicy allowAll() {
        return peer -> true;
    }

    /**
     * Accepts the listed addresses.
     *
     * @param addresses the addresses
     * @return the policy
     */
    static ConnectionPolicy allow(InetAddress... addresses) {
        Set<InetAddress> permitted = Set.of(addresses);
        return permitted::contains;
    }

    /**
     * Accepts the addresses of a network.
     *
     * @param network      an address of the network
     * @param prefixLength the number of leading bits that must agree
     * @return the policy
     */
    static ConnectionPolicy subnet(InetAddress network, int prefixLength) {
        byte[] expected = network.getAddress();
        if (prefixLength < 0 || prefixLength > expected.length * 8) {
            throw new IllegalArgumentException("prefix length out of range: " + prefixLength);
        }
        return peer -> {
            byte[] actual = peer.getAddress();
            if (actual.length != expected.length) {
                return false;
            }
            for (int bit = 0; bit < prefixLength; bit++) {
                int mask = 0x80 >>> bit % 8;
                if ((actual[bit / 8] & mask) != (expected[bit / 8] & mask)) {
                    return false;
                }
            }
            return true;
        };
    }
}
