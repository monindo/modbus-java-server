# Documentation of modbus-java-server

Start with [Make your first server](tutorials/first-server.md). Then use the how-to guides for a task, the reference
for exact names and defaults, and the explanation to understand the design.

The shared values, failures, events and TLS settings are in the documentation of modbus-java-common.

## Tutorials

| Page | Content |
|---|---|
| [Make your first server](tutorials/first-server.md) | Give a value, see a refused write, then permit one register |

## How-to guides

| Page | Content |
|---|---|
| [Serve your data](how-to/serve-data.md) | Write a data model and start a server |
| [Secure a server with TLS and roles](how-to/secure-with-tls-and-roles.md) | Use Modbus/TCP Security |
| [Run the simulator](how-to/run-the-simulator.md) | Get a device to test a client |
| [Accept a faulty client](how-to/accept-a-faulty-client.md) | Accept a fault of a client |
| [Report a protocol anomaly](how-to/report-a-protocol-anomaly.md) | Log an anomaly and send it to the maintainers |

## Reference

| Page | Content |
|---|---|
| [Server reference](reference/server-api.md) | Settings, policies, checks and functions |
| [Compatibility](reference/compatibility.md) | The third-party clients that the server was tested against |
| [Dependency licences](reference/dependency-licenses.md) | Licences of what the library uses |

## Explanation

| Page | Content |
|---|---|
| [Security of the server](explanation/security.md) | Why the server refuses by default, the order of its checks and its limits |

## Maintenance

Each page describes the current code. Update a page when the public API, a default or a behaviour that it describes
changes. `DocsConsistencyTest` checks that every page is in this index and that its links resolve.
