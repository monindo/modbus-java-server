# modbus-java-server

[![Maven](https://img.shields.io/maven-metadata/v?metadataUrl=https%3A%2F%2Fmaven.monindo.com%2Fcom%2Fmonindo%2Fprotocol%2Fmodbus-server%2Fmaven-metadata.xml&label=maven.monindo.com)](https://maven.monindo.com/com/monindo/protocol/modbus-server/maven-metadata.xml)
[![Javadoc](https://img.shields.io/maven-metadata/v?metadataUrl=https%3A%2F%2Fmaven.monindo.com%2Fcom%2Fmonindo%2Fprotocol%2Fmodbus-server%2Fmaven-metadata.xml&label=Javadoc&color=blue)](https://maven.monindo.com/com/monindo/protocol/modbus-server/0.2.0/javadoc/index.html)
[![SBOM](https://img.shields.io/badge/SBOM-CycloneDX-blue)](https://maven.monindo.com/com/monindo/protocol/modbus-server/0.2.0/modbus-server-0.2.0-cyclonedx.json)
[![Licence](https://img.shields.io/github/license/monindo/modbus-java-server)](LICENSE)
[![Java 21](https://img.shields.io/badge/Java-21%2B-orange)](https://openjdk.org/projects/jdk/21/)

A Modbus server (slave) library for Java applications that give their data to Modbus clients. It serves Modbus TCP,
Modbus/TCP Security, and RTU or ASCII on a serial line. It is part of the
[Monindo protocol libraries](#monindo-protocol-libraries).

`com.monindo.protocol:modbus-server` · Java 21 or later · AGPL-3.0-only · no runtime dependency outside the JDK and
modbus-java-common

**Tested against the clients of four independent Modbus implementations, over Modbus TCP:** 36 of 36 checks pass.
See the [compatibility matrix](docs/reference/compatibility.md).

## Good at

- Closed by default: the server admits no client and accepts no write until the application allows them.
- Policies for connections, reads, writes and diagnostic control. With Modbus/TCP Security, a policy can use the role
  in the client certificate.
- Strict checks of each request, in a fixed order, before your data model sees it.
- Limits on connections (32 in total, 8 for each peer), concurrent requests, request rate and idle time.
- Modbus TCP, Modbus/TCP Security with TLS 1.3 or 1.2, an RTU or ASCII slave, and serial frames over TCP as a
  gateway sends them.
- A data model with the four Modbus tables. The optional functions answer "not supported" until you implement them.
  A simulator gives you a device to test a client.

## Good to know

- Version 0.x: the API can change before 1.0.
- RTU and ASCII were not tested with a third-party master. No physical device or serial hardware was used. See
  [Compatibility](docs/reference/compatibility.md).
- By default, every admitted client can read. Set a read policy to limit the reads.
- The default mask write (22) and read/write (23) of a data model are not atomic. Implement them in your model if
  you need atomic operations.
- The server refuses a request that breaks the protocol. If it can accept the fault, the log line gives the builder
  flag to add, for example `.tolerate(ServerTolerance.TRAILING_BYTES)`. See
  [Accept a faulty client](docs/how-to/accept-a-faulty-client.md).
- To use a serial port of the computer, add [modbus-java-serial](https://github.com/monindo/modbus-java-serial) or
  write your own serial channel.

## Add the dependency

The library is in the Maven repository of Monindo. Add the repository to the `pom.xml` of your project:

```xml
<repositories>
    <repository>
        <id>monindo</id>
        <url>https://maven.monindo.com</url>
    </repository>
</repositories>
```

Then add the dependency:

```xml
<dependency>
    <groupId>com.monindo.protocol</groupId>
    <artifactId>modbus-server</artifactId>
    <version>0.2.0</version>
</dependency>
```

With Gradle:

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.monindo.com")
}

dependencies {
    implementation("com.monindo.protocol:modbus-server:0.2.0")
}
```

The server brings modbus-common with it.

## Quick start

Add `com.monindo.protocol:modbus-server` to your project (see [Add the dependency](#add-the-dependency)).

```java
InMemoryDataModel data = new InMemoryDataModel(1000);
InetAddress address = InetAddress.getByName("192.0.2.10");
try (ModbusServer server = ModbusServer.tcp(address, data)
        .connections(ConnectionPolicy.allow(InetAddress.getByName("192.0.2.20")))
        .anomalyReports(true)
        .build()) {
    server.start();
    Thread.currentThread().join();
}
```

This server admits one client and refuses its writes. Continue with [Serve your data](docs/how-to/serve-data.md).

## Documentation

| You want to | Read |
|---|---|
| Serve the data of your application | [Serve your data](docs/how-to/serve-data.md) |
| Use Modbus/TCP Security and roles | [Secure a server with TLS and roles](docs/how-to/secure-with-tls-and-roles.md) |
| Test a client without a device | [Run the simulator](docs/how-to/run-the-simulator.md) |
| Accept the fault of a client | [Accept a faulty client](docs/how-to/accept-a-faulty-client.md) |
| Send a protocol anomaly to the maintainers | [Report a protocol anomaly](docs/how-to/report-a-protocol-anomaly.md) |
| Look up settings, policies and functions | [Server reference](docs/reference/server-api.md) |
| See the tested clients | [Compatibility](docs/reference/compatibility.md) |
| See every public class and method | [Javadoc](https://maven.monindo.com/com/monindo/protocol/modbus-server/0.2.0/javadoc/index.html) |
| See every page | [Documentation](docs/README.md) |
| See what changed in each version | [Changelog](CHANGELOG.md) |

## Tested with

The server was tested against unmodified third-party projects, each in a container on the test
computer. No physical device was tested.

- pymodbus 3.16.3 client
- libmodbus 3.2.0 client
- j2mod 3.4.0 client
- simonvetter/modbus 1.6.4 client, over Modbus TCP and Modbus/TCP Security
- OpenSSL 3.5.10 TLS client

See the [compatibility matrix](docs/reference/compatibility.md).

## Build

To build the library from the sources, you need JDK 21 or later and Maven 3.9 or later. Clone the repositories side
by side, then install them in this order:

```bash
git clone https://github.com/monindo/modbus-java-common.git
git clone https://github.com/monindo/modbus-java-server.git
cd modbus-java-common && mvn -B install
cd ../modbus-java-server && mvn -B install
```

## Security

Plain Modbus has no authentication and no encryption. Modbus/TCP Security adds TLS with client certificates, and a
role in the certificate can limit what a client does. The server admits no client and accepts no write until the
application allows them. Use it on a segmented network, and let a firewall restrict access to the Modbus port. The
project does not claim IEC 62443 compliance or certification.

To report a vulnerability, read [SECURITY.md](SECURITY.md). To report a bug or ask for a feature, read
[CONTRIBUTING.md](CONTRIBUTING.md).

## SBOM and signatures

Each release in the Maven repository has an SBOM, in the CycloneDX format. It lists the library and its dependencies,
with their versions and licences. Read the
[SBOM of the latest release](https://maven.monindo.com/com/monindo/protocol/modbus-server/0.2.0/modbus-server-0.2.0-cyclonedx.json).

Monindo signs each file of a release with its release key. The signature of a file is the file with `.asc` added to
its name, in the same folder. The release key:

- User ID: `Monindo <dev@monindo.com>`
- Fingerprint: `9B89 50E0 AE27 1249 B236  D753 7F60 8781 D422 5E28`

To verify the jar of the latest release, download the jar and its signature, get the key from a key server, then
verify the signature:

```bash
URL=https://maven.monindo.com/com/monindo/protocol/modbus-server/0.2.0
curl -fsSLO "$URL/modbus-server-0.2.0.jar"
curl -fsSLO "$URL/modbus-server-0.2.0.jar.asc"
gpg --keyserver hkps://keys.openpgp.org --recv-keys 9B8950E0AE271249B236D7537F608781D4225E28
gpg --verify modbus-server-0.2.0.jar.asc modbus-server-0.2.0.jar
```

gpg must print `Good signature from "Monindo <dev@monindo.com>"`. If it warns that the key is not certified, make
sure that the fingerprint that it prints is the fingerprint above.

## Monindo protocol libraries

Monindo publishes open-source Java libraries and command-line tools for building and industrial automation protocols.
They share one design: Java 21 or later, no third-party runtime dependency in the core libraries, network writes
refused by a server until the application allows them, and tests against independent third-party implementations.

| Protocol | Shared layer | Client | Server | Command line | Other |
|---|---|---|---|---|---|
| BACnet | [bacnet-java-common](https://github.com/monindo/bacnet-java-common) | [bacnet-java-client](https://github.com/monindo/bacnet-java-client) | [bacnet-java-server](https://github.com/monindo/bacnet-java-server) | [bacnet-cli](https://github.com/monindo/bacnet-cli) (`bacnet`) | |
| EtherNet/IP and CIP | [ethip-java-common](https://github.com/monindo/ethip-java-common) | [ethip-java-client](https://github.com/monindo/ethip-java-client) | [ethip-java-server](https://github.com/monindo/ethip-java-server) | [ethip-cli](https://github.com/monindo/ethip-cli) (`ethip`) | |
| Modbus | [modbus-java-common](https://github.com/monindo/modbus-java-common) | [modbus-java-client](https://github.com/monindo/modbus-java-client) | [modbus-java-server](https://github.com/monindo/modbus-java-server) | [modbus-cli](https://github.com/monindo/modbus-cli) (`modbus`) | [modbus-java-serial](https://github.com/monindo/modbus-java-serial) (serial ports) |
| S7comm | [s7comm-java-common](https://github.com/monindo/s7comm-java-common) | [s7comm-java-client](https://github.com/monindo/s7comm-java-client) | [s7comm-java-server](https://github.com/monindo/s7comm-java-server) | [s7comm-cli](https://github.com/monindo/s7comm-cli) (`s7`) | |

## Licence

AGPL-3.0-only. See [LICENSE](LICENSE) and [NOTICE](NOTICE).

MODBUS is a registered trademark of Schneider Electric USA, Inc., used under licence by the Modbus Organization, Inc.
This project is not affiliated with or endorsed by them.
