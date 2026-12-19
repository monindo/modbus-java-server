/**
 * The Modbus server (slave): it serves the data of an application to Modbus clients over Modbus TCP, Modbus/TCP
 * Security (TLS), and RTU or ASCII on a serial line or through a gateway.
 *
 * {@snippet id=quick-start :
 * InMemoryDataModel data = new InMemoryDataModel(1000);   // 1000 items in each of the four tables
 * data.setInputRegister(0, 215);                          // 21.5 with one decimal
 *
 * ModbusServer server = ModbusServer.tcp(InetAddress.getByName("192.0.2.10"), data)   // port 502
 *         .connections(ConnectionPolicy.subnet(InetAddress.getByName("192.0.2.0"), 24))
 *         .build();                           // no client can write until writes(...) permits it
 * server.start();
 * }
 *
 * <h2>Where to start</h2>
 * <ul>
 *   <li>{@link com.monindo.protocol.modbus.server.ModbusDataModel}: give the data of the application to the
 *       server. {@link com.monindo.protocol.modbus.server.InMemoryDataModel} is ready for simulations and
 *       tests.</li>
 *   <li>{@link com.monindo.protocol.modbus.server.ModbusServer}: create the server, set its policies and limits,
 *       start it. Its description lists the defaults, the checks and the rules for threads.</li>
 *   <li>{@link com.monindo.protocol.modbus.server.ConnectionPolicy} and
 *       {@link com.monindo.protocol.modbus.server.RequestPolicy}: decide which clients can connect, read and
 *       write.</li>
 *   <li>{@link com.monindo.protocol.modbus.server.ServerTolerance}: accept a known fault of a client.</li>
 * </ul>
 *
 * <h2>Design</h2>
 * <ul>
 *   <li>Closed by default: no default bind address, no client can connect and no client can write until the
 *       application permits it.</li>
 *   <li>Strict: the server checks each request before the data model sees it. It refuses a request that breaks the
 *       protocol.</li>
 *   <li>Bounded: connections, requests at the same time, requests in a second, and each wait have a limit.</li>
 *   <li>No dependency outside the JDK and the module {@code com.monindo.protocol.modbus.common}, which this module
 *       requires transitively.</li>
 * </ul>
 *
 * @spec https://www.modbus.org/file/secure/modbusprotocolspecification.pdf
 *       MODBUS Application Protocol Specification V1.1b3
 */
module com.monindo.protocol.modbus.server {
    requires transitive com.monindo.protocol.modbus.common;

    exports com.monindo.protocol.modbus.server;
}
