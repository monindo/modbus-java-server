# Serve your data

This guide shows how to serve the data of your application.

1. Write a class that implements `ModbusDataModel`. To refuse an address, throw `ModbusDataException`.

   ```java
   final class Tank implements ModbusDataModel {

       @Override
       public RegisterValues readHoldingRegisters(RequestContext context, int address, int quantity) {
           if (address != 0 || quantity != 1) {
               throw new ModbusDataException(ExceptionCode.ILLEGAL_DATA_ADDRESS);
           }
           return RegisterValues.of(level());
       }

       // Implement the other five methods in the same way.
   }
   ```

2. Keep each method fast. It runs on the thread of the connection, and several connections can call it at once.

3. Create the server. Give the address to bind and the clients that can connect.

   ```java
   ModbusServer server = ModbusServer.tcp(InetAddress.getByName("192.0.2.10"), new Tank())
           .connections(ConnectionPolicy.subnet(InetAddress.getByName("192.0.2.0"), 24))
           .anomalyReports(true)
           .build();
   ```

4. If clients must write, permit the writes that you want. This example permits registers 100 to 109.

   ```java
   RequestPolicy setpoints = context -> context.address() >= 100 && context.address() + context.quantity() <= 110;
   ```

   Give it to the builder with `writes(setpoints)`.

5. Call `start()`. Call `close()` to stop.

To serve a serial line, use `ModbusServer.serial(channels, mode, settings, unit, model)`.
