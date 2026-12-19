package com.monindo.protocol.modbus.server;

import java.util.Objects;
import java.util.Set;

/**
 * Decides if a request is permitted. A refused request gets exception 01 (illegal function), and the event
 * {@code REQUEST_DENIED}. The builder of the server takes three policies: reads, writes and diagnostic control.
 *
 * {@snippet class=JavadocSnippetsTest region=role-policy}
 *
 * <p>The server calls a policy on the thread of the connection, for each request: keep it short and thread-safe. If
 * the policy throws an exception, the request gets exception 04 (server device failure).
 */
@FunctionalInterface
public interface RequestPolicy {

    /**
     * Decides on one request.
     *
     * @param context the request
     * @return {@code true} to permit it
     */
    boolean permits(RequestContext context);

    /**
     * Refuses each request. It is the default for writes and for diagnostic control.
     *
     * @return the policy
     */
    static RequestPolicy denyAll() {
        return context -> false;
    }

    /**
     * Permits each request. It is the default for reads.
     *
     * @return the policy
     */
    static RequestPolicy allowAll() {
        return context -> true;
    }

    /**
     * Permits the TLS clients whose certificate has one of the roles. A client without a role is refused, and so is
     * each client without TLS.
     *
     * @param roles the role strings, compared exactly, case included
     * @return the policy
     */
    static RequestPolicy roles(String... roles) {
        Set<String> permitted = Set.of(roles);
        return context -> context.role().map(permitted::contains).orElse(false);
    }

    /**
     * Permits what both policies permit. The second policy decides only if this one permits.
     *
     * @param other the second policy
     * @return the policy
     */
    default RequestPolicy and(RequestPolicy other) {
        Objects.requireNonNull(other, "other");
        return context -> permits(context) && other.permits(context);
    }
}
