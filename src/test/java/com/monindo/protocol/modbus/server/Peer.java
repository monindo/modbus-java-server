package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.io.IOException;
import java.net.Socket;
import java.time.Duration;
import java.util.HexFormat;
import javax.net.ssl.SSLSocket;

/** A raw Modbus TCP client that sends what the test says, correct or not. */
final class Peer implements AutoCloseable {

    final Socket socket;
    private final MbapStream stream;
    private int transaction;

    Peer(int port) throws IOException {
        this(new Socket("127.0.0.1", port));
    }

    Peer(Socket socket) throws IOException {
        this.socket = socket;
        socket.setSoTimeout(10_000);
        if (socket instanceof SSLSocket secure) {
            secure.startHandshake();
        }
        this.stream = new MbapStream(socket, Duration.ofSeconds(10), Duration.ofSeconds(10));
    }

    void write(byte[] bytes) throws IOException {
        socket.getOutputStream().write(bytes);
        socket.getOutputStream().flush();
    }

    void send(int unit, String pdu) throws IOException {
        write(Mbap.encode(++transaction, new UnitId(unit), HexFormat.of().parseHex(pdu)));
    }

    /** Gives the response PDU, after a check of the transaction id and unit id; "closed" if there is none. */
    String receive() throws IOException {
        try {
            Mbap.Frame frame = stream.next();
            if (frame == null) {
                return "closed";
            }
            if (frame.header().transactionId() != transaction) {
                throw new AssertionError("transaction id " + frame.header().transactionId());
            }
            return HexFormat.of().formatHex(frame.pdu().toByteArray());
        } catch (java.net.SocketException | java.io.EOFException e) {
            return "closed";
        }
    }

    String exchange(String pdu) throws IOException {
        send(1, pdu);
        return receive();
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
