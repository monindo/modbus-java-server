package com.monindo.protocol.modbus.server;

import java.net.InetAddress;
import java.util.Set;

/**
 * Decides which clients can connect to a TCP server, from their IP address. A refused connection closes at once and
 * gives the event {@code CONNECTION_REJECTED}. The default refuses each client.
 *
 * {@snippet :
 * ConnectionPolicy plant = ConnectionPolicy.subnet(InetAddress.getByName("192.0.2.0"), 24);   // 192.0.2.0 to .255
 * }
 *
 * <p>The server calls the policy on its accept thread: keep it short. If the policy throws an exception, the server
 * refuses the connection.
 *
 * <p>An IP address is easy to forge on some networks. To authenticate clients, use Modbus/TCP Security: each client
 * then needs a certificate.
 */
@FunctionalInterface
public interface ConnectionPolicy {

    /**
     * Decides on one connection.
     *
     * @param peer the IP address of the client
     * @return {@code true} to accept it
     */
    boolean accepts(InetAddress peer);

    /**
     * Accepts no client. It is the default.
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
     * Accepts the listed addresses only.
     *
     * @param addresses the IP addresses of the clients
     * @return the policy
     * @throws IllegalArgumentException if an address is listed twice
     */
    static ConnectionPolicy allow(InetAddress... addresses) {
        Set<InetAddress> permitted = Set.of(addresses);
        return permitted::contains;
    }

    /**
     * Accepts the addresses of one network. An IPv4 network accepts no IPv6 client, and the reverse.
     *
     * @param network      an address of the network
     * @param prefixLength the number of leading bits that must agree: 0 to 32 for IPv4, 0 to 128 for IPv6
     * @return the policy
     * @throws IllegalArgumentException if the prefix length is out of range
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
