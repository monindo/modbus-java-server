package com.monindo.protocol.modbus.server;

import java.util.Objects;
import java.util.Set;

/** Decides if a request is permitted. A refused request gets exception 01. */
@FunctionalInterface
public interface RequestPolicy {

    /**
     * Decides.
     *
     * @param context the request
     * @return {@code true} to permit it
     */
    boolean permits(RequestContext context);

    /**
     * Refuses everything.
     *
     * @return the policy
     */
    static RequestPolicy denyAll() {
        return context -> false;
    }

    /**
     * Permits everything.
     *
     * @return the policy
     */
    static RequestPolicy allowAll() {
        return context -> true;
    }

    /**
     * Permits clients whose certificate has one of the roles. A client without a role is refused.
     *
     * @param roles the role strings, compared exactly
     * @return the policy
     */
    static RequestPolicy roles(String... roles) {
        Set<String> permitted = Set.of(roles);
        return context -> context.role().map(permitted::contains).orElse(false);
    }

    /**
     * Permits what both policies permit.
     *
     * @param other the second policy
     * @return the policy
     */
    default RequestPolicy and(RequestPolicy other) {
        Objects.requireNonNull(other, "other");
        return context -> permits(context) && other.permits(context);
    }
}
