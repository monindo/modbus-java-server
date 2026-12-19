package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.anomaly.AnomalyFixtures;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Every anomaly fixture of this repository ({@code src/test/anomalies}) keeps the outcome that the standard requires.
 * A fixture without an {@code expected} outcome fails and prints what the server does now.
 */
class AnomalyRegressionTest {

    @TestFactory
    Stream<DynamicTest> everyFixtureKeepsItsExpectedOutcome() {
        return AnomalyFixtures.tests(null);
    }
}
