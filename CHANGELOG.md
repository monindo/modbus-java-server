# Changelog

The changes in each released version of this library, the most recent first. Each version also has a release page on
GitHub, with how to get the files and how to verify them.

## 0.2.2 - 2026-12-30

- The code of the library did not change since 0.2.1.
- The library now brings modbus-common 0.2.2. Its change has an effect on a client, not on a server. Its
  [release notes](https://github.com/monindo/modbus-java-common/releases/tag/v0.2.2) give the changes.

## 0.2.1 - 2026-12-27

- Security: on an RTU line with several slaves, the server no longer reads the response of another slave as a request.
  Before, it could then do a command that was only data in that response, if your policies permitted the command.
- Correction: on such a line, the server no longer loses a request that follows the exception response of another slave
  without a silence.
- Serial line counters, behaviour: the responses of other slaves count as bus messages. Before, each one counted as a
  checksum error.
- Listen-only mode, correction: the server sends nothing. Before, it sent an exception response to a request that it
  refused.
- Exceptions, behaviour: a serial line function that the server does not serve gets exception 01, also when its data is
  wrong. Before, wrong data could give exception 03.
- Exceptions, behaviour: the same applies to a sub-function of function 08 that the server does not have.
- Event log, correction: the send event of function 12 now shows exception 07.
- Documentation: the reference page of the server describes the shared line, the listen-only mode and exception 01.
- Documentation: the compatibility page now gives the correct Java version of the tests, Java 21.
- Documentation: the issue form for protocol anomalies takes the anomaly report only. Send a report of `modbus probe` by
  e-mail: it holds the address and the values of a device.

## 0.2.0 - 2026-12-25

- Statistics: `statistics().unit(…)` gives the counters of one unit. The diagnostic events name the unit.
- Serial line, behaviour: one platform thread runs the line and calls your data model. A port that blocks no longer holds
  the threads of other work. TCP connections stay on virtual threads.
- Serial line, behaviour: each failure to open the port in `start()` is an `IOException` with its cause. Before, an
  unchecked exception could come out.
- Serial line, behaviour: RTU refuses 7 data bits with an `IllegalArgumentException`. The baud rate starts at 110 bit/s.
- Security: the server closes a serial channel whose open fails with an unchecked exception, then tries again. Before, the
  channel stayed open.
- Tests: Modbus/TCP Security is now tested with two third-party products, simonvetter/modbus 1.6.4 and OpenSSL 3.5.10.
  The tests include roles, refused certificates and resumed sessions.
- Documentation: the pages have a new structure and new addresses. There is a new tutorial, and a page about the security
  of the server.

## 0.1.3 - 2026-12-22

- Security: for function 23, the read policy now sees the range that is read. Before, a client could read addresses that
  the policy refused.
- Security: the write policy and the data model of function 23 still see the range that is written.
- Security: serial frames over TCP now keep the limits on request rate, concurrent requests and write time. Before, the
  server did not apply them.
- Serial frames over TCP now use `frameSilence` and `asciiGap` of the builder.
- Security: an active session with serial frames over TCP now counts as active when the server chooses an idle session
  to close.
- Each bad serial frame now counts once in the communication error counter of function 08.
- After `close()`, your `DiagnosticListener` still gets the waiting events. The library no longer interrupts it.
- A second `ModbusTls` build now fails with `IllegalStateException`. Call `identity(...)` again before you build again.
- The issue form for protocol anomalies also accepts a probe report of the `modbus` command-line tool.
- The library is now published in the Maven repository https://maven.monindo.com. Add this repository to your build.
- The README links to the API documentation and the SBOM, and tells how to verify a file.

## 0.1.2 - 2026-12-19

- New builder option `anomalyReports(boolean)`, off by default. The server then logs one line on the logger
  `com.monindo.protocol.modbus.anomaly` for each anomaly in the malformed requests of a client. It logs the same
  anomaly again at most once an hour, and at most 10 lines a minute.
- A report covers a request that does not decode or has bytes after its end. It also covers an MBAP header with another
  protocol id, or one that the server cannot read.
- With reports, the server answers the request or closes the connection as it does without them. The diagnostic event
  gives the report id.
- The new guide "Report a protocol anomaly" and a GitHub issue form help you send a report.
- Security: a report holds the request. It removes file record contents, device-specific data and the address of the
  client. Register addresses and values stay.
- Security: an unexpected exception in a decoder now also gives a `MALFORMED_FRAME` event. Its report asks you to send it
  privately, not in a public issue.
- Breaking, from modbus-common 0.1.2: it removes `RegisterConversions` and `RegisterByteOrder`, and `WordOrder` has new
  constants. A data model that uses them does not compile.
- API documentation: `ModbusServer` describes its closed defaults, its lifecycle, the order of its checks, its policies
  and its threads. `ModbusDataModel` tells what the server checks before each call.
- API documentation: each method gives its ranges and exceptions. The examples compile with the tests. Links to the
  types of modbus-common go to javadoc.io. The footer names the AGPL licence.
- Security: GitHub no longer builds the files for Maven Central and no longer records their build provenance. The
  repository has no GitHub workflow now.
- A new `CHANGELOG.md` lists the changes of each version. The README links to it.
- Build: `mvn -B install` now also makes the API documentation. A missing or broken documentation comment fails the
  build.

## 0.1.1 - 2026-12-16

- No change to the code or the tests. The server behaves as in 0.1.0.
- Maven Central has the library. Add `com.monindo.protocol:modbus-server:0.1.1` to your build. It brings modbus-common
  0.1.1 with it.
- The POM gives the project page and the developer, as Maven Central requires.
- The README shows the dependency for Maven and for Gradle.
- A GitHub workflow builds and tests the release tag on Java 21, and makes the files for Maven Central. GitHub records
  the build provenance of each jar.

## 0.1.0 - 2026-12-16

- First public release.
- Modbus TCP, Modbus/TCP Security with roles, and RTU or ASCII.
- An in-memory data model, or a data model of your own.
- Diagnostics (function 08) and the event log.
- A simulator that you can run from the command line.
- Strict by default. Opt-in tolerances accept known faults of clients, and the log line names the builder flag to add.
- Security: the server is closed by default. It admits no client and accepts no write until the application allows them.
  The rate limit applies to each connection.
