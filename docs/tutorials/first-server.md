# Make your first server

In this tutorial you write a small server on your computer. It gives a temperature, refuses writes, and then accepts
writes to one register. You need no real device.

You need JDK 21 or later and Maven 3.9 or later. To test the server, you also need the `modbus` command of
[modbus-cli](https://github.com/monindo/modbus-cli), or another Modbus client.

## 1. Make a project

Make a Maven project and [add the dependency](../../README.md#add-the-dependency) `modbus-server`.

## 2. Write the program

Save this text as `FirstServer.java`, in the Java source directory of the project:

```java
import com.monindo.protocol.modbus.server.ConnectionPolicy;
import com.monindo.protocol.modbus.server.InMemoryDataModel;
import com.monindo.protocol.modbus.server.ModbusServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;

public final class FirstServer {

    public static void main(String[] args) throws Exception {
        InMemoryDataModel data = new InMemoryDataModel(1000);
        data.setInputRegister(0, 215);

        InetAddress local = InetAddress.getByName("127.0.0.1");
        try (ModbusServer server = ModbusServer.tcp(new InetSocketAddress(local, 1502), data)
                .connections(ConnectionPolicy.allow(local))
                .anomalyReports(true)
                .build()) {
            server.start();
            System.out.println("listening on 127.0.0.1:1502");
            Thread.currentThread().join();
        }
    }
}
```

`InMemoryDataModel` keeps the four Modbus tables in memory. Here, input register 0 holds a temperature in tenths of a
degree: 215 is 21.5.

## 3. Read the value

Run the program. In a second terminal, run:

```bash
modbus --tcp 127.0.0.1:1502 read ir:0
```

The value is 215.

## 4. See a refused write

```bash
modbus --tcp 127.0.0.1:1502 write hr:10 5
```

Answer `yes` to the question. The server refuses the write with an exception response. A server accepts no write until
you permit it.

## 5. Permit one write

1. Stop the program with Ctrl+C.
2. Add this line before `.build()`:

```java
                .writes(context -> context.address() == 10 && context.quantity() == 1)
```

3. Run the program, then send the write again. The server accepts it.
4. Read the register with `modbus --tcp 127.0.0.1:1502 read hr:10`. The value is 5.
5. Write another register, for example `hr:11`. The server refuses it.

## Next steps

- [Serve your data](../how-to/serve-data.md) with a data model of your own.
- [Security of the server](../explanation/security.md).
