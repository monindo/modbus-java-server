# Accept a faulty client

The server is strict by default. Some clients do not follow the protocol. A tolerance is a builder flag that accepts
one kind of fault: `.tolerate(ServerTolerance.X)`.

## Find the fault

1. Keep the server strict.
2. Let the client send its request.
3. Find the log line of the logger `com.monindo.protocol.modbus`.
4. Look for `refused by strict mode`. The line gives the exact flag to add to the builder.

```text
modbus MALFORMED_FRAME 10.0.0.9: protocol id is not 0: request discarded [refused by strict mode. To accept it, add .tolerate(ServerTolerance.PROTOCOL_ID) to the builder]
```

## Accept the fault

```java
ModbusServer server = ModbusServer.tcp(address, model)
        .connections(peer -> peer.isLoopbackAddress())
        .tolerate(ServerTolerance.PROTOCOL_ID)
        .anomalyReports(true)
        .build();
```

A tolerance applies to all clients of the server. For one faulty client, you can run a second server on another port.

## When the server refuses for another reason

A line with `refused by policy` or `refused by a limit` is not about strict mode. No tolerance changes it. The line
names the builder method that decides. Change that setting only if the client must have the access.

```text
modbus REQUEST_DENIED 10.0.0.9: function 6 to unit 1 [refused by policy. The builder method .writes(...) decides]
```

The meaning of each tolerance is in the [server reference](../reference/server-api.md#tolerances).
