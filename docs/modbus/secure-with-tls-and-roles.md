# Secure a server with TLS and roles

This guide shows how to use Modbus/TCP Security. You need the key store of the server and a trust store with the
authority of the clients. Each client certificate can carry a role.

1. Build the TLS settings.

   ```java
   ModbusTls tls = ModbusTls.builder().identity(identity, password).trust(trust).build();
   ```

2. Set the TLS settings and the policies. The default port becomes 802.

   ```java
   ModbusServer server = ModbusServer.tcp(address, model)
           .tls(tls)
           .connections(ConnectionPolicy.allowAll())
           .reads(RequestPolicy.roles("Operator", "Viewer"))
           .writes(RequestPolicy.roles("Operator"))
           .anomalyReports(true)
           .build();
   ```

3. Set the read policy. Without it, every client with a trusted certificate can read, also without a role.

4. Start the server.

A refused request gets exception 01 and gives the event `REQUEST_DENIED`.
