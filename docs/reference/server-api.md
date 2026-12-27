# Server reference

`com.monindo.protocol.modbus.server.ModbusServer`.

## Creation

| Method | Line |
|---|---|
| `tcp(bindAddress, model)` | Modbus TCP, port 502, or 802 with TLS |
| `tcp(socketAddress, model)` | a chosen port; 0 takes a free one |
| `serial(channels, mode, settings, unit, model)` | RTU or ASCII slave |

`serialFramesOverTcp(mode)` makes a TCP server speak serial frames, as a gateway does. It needs `units`. The TCP
limits and time limits apply to these connections too.

## Policies

| Setting | Default | Controls |
|---|---|---|
| `connections` | nobody | who can connect |
| `reads` | all | functions that change nothing |
| `writes` | nothing | 05, 06, 15, 16, 21, 22 and 23 (23 also needs the read policy) |
| `diagnosticControl` | nothing | restart, listen only, clear counters, ASCII delimiter |

For function 23, `reads` sees the address range that is read, and `writes` sees the range that is written.

## Checks, in order

Connection policy and limits, TLS, header, rate, unit id, concurrent requests, request format and values, listen-only
mode, request policy, data model.

A serial line function that the server does not serve gets exception 01, also when its data is wrong. The same applies
to a diagnostics sub-function that the server does not have.

## Settings

| Builder method | Default |
|---|---|
| `maxConnections(total, perPeer)` | 32, 8 |
| `closeIdleAtLimit` | on |
| `idleTimeout` | 10 min |
| `receiveTimeout`, `writeTimeout` | 10 s |
| `maxConcurrentRequests` | 16 |
| `maxRequestsPerSecond` (one connection) | 1000 |
| `units` | every unit id on TCP |
| `serialLineFunctions` | with serial frames only |
| `frameSilence`, `asciiCharacterTimeout`, `reopenDelay` | 50 ms, 1 s, 1 s |
| `anomalyReports` | off; see [Report a protocol anomaly](../how-to/report-a-protocol-anomaly.md) |

## Tolerances

A refusal by strict mode says which flag to add, in the log.

`tolerate(ServerTolerance...)` accepts faults of clients. By default the server accepts none. Each call replaces the
previous one.

| `ServerTolerance` | The server accepts | Applies to |
|---|---|---|
| `PROTOCOL_ID` | a request whose protocol id is not 0; the response has protocol id 0 | Modbus TCP |
| `TRAILING_BYTES` | bytes after the end of the request PDU | all |

A tolerance never changes what a policy permits.

## Data model

The mandatory methods read and write the four tables. The other methods have a default: mask write and read/write are
built from the mandatory ones and are not atomic; FIFO, file records, identification, exception status and server id
answer "not supported" until you implement them. `InMemoryDataModel` keeps four tables in memory.

## Serial behaviour

A slave answers only its own addresses, never a broadcast, and never a frame with a bad check.

Other slaves can share the line. The server does not use their requests and their responses as requests. It counts them
as messages on the bus only.

In listen-only mode, the server sends nothing, also no exception response. A restart request that `diagnosticControl`
permits ends this mode.

RTU needs 8 data bits: `serial` refuses 7.

One platform thread serves the line, because a serial port can block in native code. It also calls the data model. A TCP
connection has a virtual thread.

## Statistics

`statistics()` gives the counters of the server, and `statistics().unit(id)` the counters of one unit id.
