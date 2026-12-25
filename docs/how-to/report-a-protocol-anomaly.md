# Report a protocol anomaly

A protocol anomaly is a request that the server cannot decode, or an MBAP header that it refuses. Either the client
or the server is at fault. Use this guide to log these anomalies and to send one to the maintainers of the server.
They can then find the cause, and fix the server when it is at fault.

## Turn on the reports

Set `anomalyReports(true)` on the builder:

```java
ModbusServer server = ModbusServer.tcp(address, model)
        .connections(peer -> peer.isLoopbackAddress())
        .anomalyReports(true)
        .build();
```

The server then writes one line for each anomaly to the `System.Logger` named `com.monindo.protocol.modbus.anomaly`,
at level `WARNING`. The server sends nothing to the network or to the maintainers. It answers the request, or closes
the connection, as it does without reports.

## Route the lines to your log

By default, `System.Logger` writes to `java.util.logging`. If your application uses another logging framework,
install its `System.Logger` bridge. Do not filter out level `WARNING` of the logger
`com.monindo.protocol.modbus.anomaly`.

## Find the line of an anomaly

Each line starts with `Modbus anomaly report <id>`. One line holds the whole report.

The diagnostic event of the anomaly has the same id: its detail ends with `(report <id>)`. Search the log for the id
to find the line.

## Read the line before you send it

The line holds the request, the versions of the library and of Java, and the name of the operating system.

The server removes from the request:

- the contents of file records,
- the data of function codes that the standard does not define.

The address of the client is not in the line: the server writes `192.0.2.10` or `2001:db8::a` in its place.

Numbers stay in the request, such as register addresses and values. If one of them must stay private, do not send
the line. Do not change the line: the maintainers check it against its hash.

The [report format](https://github.com/monindo/modbus-java-common/blob/main/docs/reference/anomaly-reports.md) lists
every field.

## Open the issue

1. Search the issues of the server for the signature in the issue title, for example
   `pdu/MALFORMED_FRAME/write-multiple-registers/4c1d`. If an issue has it, add your line there as a comment.
2. Otherwise, open the link in the line. It opens the issue form with its title filled in.
3. Paste the whole line into the field "Anomaly report".
4. Give the vendor, the model and the software version of the client that sent the request.
5. Tell what the client tried to do, and how often the anomaly occurs.
6. Submit the issue.

## Report a possible security issue

Some lines say `possible security issue in the library` and have no issue link. Do not open a public issue for
these lines. Send the line by e-mail, as the [security policy](../../SECURITY.md) tells.

## How often a line appears

- The server writes one line for one anomaly.
- It writes the same anomaly again at most once an hour, with the number of occurrences.
- It writes at most 10 lines in a minute.

A fault that you accept with `tolerate(...)` gives no line. A serial frame with a bad CRC or LRC gives no line.
