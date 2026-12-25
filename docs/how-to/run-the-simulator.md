# Run the simulator

Use the simulator to test a client without a device. It has four zeroed tables of 10000 items.

1. Put `modbus-server` and `modbus-common` on the class path.

2. Run the program. Without arguments it listens on the loopback address, port 1502, and refuses writes.

   ```
   java -cp modbus-server.jar:modbus-common.jar com.monindo.protocol.modbus.server.simulator.Simulator
   ```

3. To accept writes or another address, give the arguments.

   ```
   java -cp modbus-server.jar:modbus-common.jar com.monindo.protocol.modbus.server.simulator.Simulator \
       192.0.2.10 1502 --writable
   ```

The simulator admits every client that can reach the address. Do not run it in a plant network.
