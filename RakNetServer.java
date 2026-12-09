package mx.puente.raknet;

import mx.puente.bedrock.BedrockListener;
import mx.puente.util.Bin;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Servidor RakNet propio, sin dependencias (solo java.net / java.nio).
 * Fase 1: aparece en la lista de Bedrock.
 * Fase 2: abre conexiones, recibe paquetes de juego y lee el login.
 */
public final class RakNetServer implements Runnable {

    public static final byte[] MAGIC = {
            0x00, (byte) 0xFF, (byte) 0xFF, 0x00, (byte) 0xFE, (byte) 0xFE, (byte) 0xFE, (byte) 0xFE,
            (byte) 0xFD, (byte) 0xFD, (byte) 0xFD, (byte) 0xFD, 0x12, 0x34, 0x56, 0x78
    };

    public static final int ID_UNCONNECTED_PING = 0x01;
    public static final int ID_UNCONNECTED_PING_OPEN = 0x02;
    public static final int ID_OPEN_REQUEST_1 = 0x05;
    public static final int ID_OPEN_REPLY_1 = 0x06;
    public static final int ID_OPEN_REQUEST_2 = 0x07;
    public static final int ID_OPEN_REPLY_2 = 0x08;
    public static final int ID_UNCONNECTED_PONG = 0x1C;

    static final InetSocketAddress SYSTEM_ADDRESS = new InetSocketAddress("255.255.255.255", 19132);
    private static final int MAX_MTU = 1400;
    private static final int MAX_SESSIONS = 200;

    private final int port;
    private final Supplier<MotdInfo> motd;
    private final BedrockListener listener;
    private final Logger log;
    private final long serverGuid = ThreadLocalRandom.current().nextLong();
    private final Map<SocketAddress, RakSession> sessions = new HashMap<>();
    private volatile int detectedProtocol = -1;

    private volatile DatagramSocket socket;
    private volatile boolean running;

    public RakNetServer(int port, Supplier<MotdInfo> motd, BedrockListener listener, Logger log) {
        this.port = port;
        this.motd = motd;
        this.listener = listener;
        this.log = log;
    }

    public BedrockListener listener() { return listener; }
    public Logger log() { return log; }
    public int detectedProtocol() { return detectedProtocol; }

    public void setDetectedProtocol(int protocol) {
        if (protocol != detectedProtocol) log.info("Protocolo Bedrock detectado: " + protocol);
        detectedProtocol = protocol;
    }

    public void start() throws SocketException {
        socket = new DatagramSocket(new InetSocketAddress(port));
        socket.setSoTimeout(10);
        running = true;
        Thread t = new Thread(this, "PuenteBedrock-RakNet");
        t.setDaemon(true);
        t.start();
        log.info("Escuchando Bedrock (UDP) en el puerto " + port);
    }

    public void stop() {
        running = false;
        if (socket != null) socket.close();
    }

    @Override
    public void run() {
        byte[] buf = new byte[2048];
        long lastTick = 0;
        while (running) {
            try {
                DatagramPacket in = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(in);
                    handle(in);
                } catch (SocketTimeoutException ignored) { }
                long now = System.currentTimeMillis();
                if (now - lastTick >= 10) {
                    lastTick = now;
                    tick(now);
                }
            } catch (Exception e) {
                if (running) log.warning("Error RakNet: " + e);
            }
        }
    }

    private void tick(long now) {
        Iterator<RakSession> it = sessions.values().iterator();
        while (it.hasNext()) {
            RakSession s = it.next();
            try {
                s.tick(now);
            } catch (Exception e) {
                log.warning("Error en sesión " + s.address() + ": " + e);
                s.closed = true;
            }
            if (s.closed) it.remove();
        }
    }

    private void handle(DatagramPacket in) throws Exception {
        if (in.getLength() < 1) return;
        ByteBuffer data = ByteBuffer.wrap(Arrays.copyOf(in.getData(), in.getLength()));
        int id = data.get(0) & 0xFF;
        SocketAddress from = in.getSocketAddress();

        RakSession session = sessions.get(from);
        if (session != null && (id & 0x80) != 0) {
            try {
                session.handleDatagram(data);
            } catch (Exception e) {
                log.warning("Paquete inválido de " + from + ": " + e);
            }
            return;
        }

        data.position(1);
        switch (id) {
            case ID_UNCONNECTED_PING, ID_UNCONNECTED_PING_OPEN -> {
                if (data.remaining() < 8 + 16) return;
                long time = data.getLong();
                if (!readMagic(data)) return;
                sendRaw(buildPong(time), from);
            }
            case ID_OPEN_REQUEST_1 -> {
                if (!readMagic(data)) return;
                int mtu = Math.min(in.getLength() + 28, MAX_MTU);
                sendRaw(new Bin.Out().b(ID_OPEN_REPLY_1).bytes(MAGIC).l(serverGuid).b(0).sh(mtu).toArray(), from);
            }
            case ID_OPEN_REQUEST_2 -> {
                if (!readMagic(data)) return;
                Bin.address(data);                     // dirección del servidor según el cliente
                int mtu = Math.min(data.getShort() & 0xFFFF, MAX_MTU);
                long clientGuid = data.getLong();
                if (sessions.size() >= MAX_SESSIONS) return;
                InetSocketAddress addr = (InetSocketAddress) from;
                sessions.put(from, new RakSession(this, addr, mtu, clientGuid));
                sendRaw(new Bin.Out().b(ID_OPEN_REPLY_2).bytes(MAGIC).l(serverGuid)
                        .address(addr).sh(mtu).b(0).toArray(), from);
            }
            default -> { }
        }
    }

    private static boolean readMagic(ByteBuffer b) {
        if (b.remaining() < 16) return false;
        byte[] magic = new byte[16];
        b.get(magic);
        return Arrays.equals(magic, MAGIC);
    }

    void sendRaw(byte[] data, SocketAddress to) {
        try {
            socket.send(new DatagramPacket(data, data.length, to));
        } catch (Exception e) {
            if (running) log.warning("No pude enviar a " + to + ": " + e.getMessage());
        }
    }

    byte[] buildPong(long time) {
        byte[] text = motd.get().toBedrockString(serverGuid, port).getBytes(StandardCharsets.UTF_8);
        return new Bin.Out().b(ID_UNCONNECTED_PONG).l(time).l(serverGuid).bytes(MAGIC)
                .sh(text.length).bytes(text).toArray();
    }

    /** Datos que se muestran en la lista de servidores de Bedrock. */
    public record MotdInfo(String line1, String line2, int protocol, String version,
                           int online, int max, String gamemode) {

        String toBedrockString(long guid, int port) {
            return String.join(";",
                    "MCPE", clean(line1), String.valueOf(protocol), version,
                    String.valueOf(online), String.valueOf(max), Long.toUnsignedString(guid),
                    clean(line2), gamemode, "1", String.valueOf(port), String.valueOf(port)) + ";";
        }

        private static String clean(String s) {
            return s == null ? "" : s.replace(";", "\\;");
        }
    }
}
