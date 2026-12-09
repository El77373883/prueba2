package mx.puente.raknet;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Servidor RakNet mínimo, sin dependencias (solo java.net / java.nio).
 * Fase 1: responde a los "Unconnected Ping" de Bedrock para que el servidor
 * aparezca en la lista con MOTD y número de jugadores.
 */
public final class RakNetServer implements Runnable {

    /** "Magic" fijo de RakNet que acompaña a los paquetes sin conexión. */
    public static final byte[] MAGIC = {
            0x00, (byte) 0xFF, (byte) 0xFF, 0x00, (byte) 0xFE, (byte) 0xFE, (byte) 0xFE, (byte) 0xFE,
            (byte) 0xFD, (byte) 0xFD, (byte) 0xFD, (byte) 0xFD, 0x12, 0x34, 0x56, 0x78
    };

    public static final int ID_UNCONNECTED_PING = 0x01;
    public static final int ID_UNCONNECTED_PING_OPEN = 0x02;
    public static final int ID_UNCONNECTED_PONG = 0x1C;

    private final int port;
    private final Supplier<MotdInfo> motd;
    private final Logger log;
    private final long serverGuid = ThreadLocalRandom.current().nextLong();

    private volatile DatagramSocket socket;
    private volatile boolean running;
    private Thread thread;

    public RakNetServer(int port, Supplier<MotdInfo> motd, Logger log) {
        this.port = port;
        this.motd = motd;
        this.log = log;
    }

    public void start() throws SocketException {
        socket = new DatagramSocket(new InetSocketAddress(port));
        running = true;
        thread = new Thread(this, "PuenteBedrock-RakNet");
        thread.setDaemon(true);
        thread.start();
        log.info("Escuchando Bedrock (UDP) en el puerto " + port);
    }

    public void stop() {
        running = false;
        if (socket != null) socket.close();
    }

    @Override
    public void run() {
        byte[] buf = new byte[1500]; // MTU típico
        while (running) {
            try {
                DatagramPacket in = new DatagramPacket(buf, buf.length);
                socket.receive(in);
                handle(in);
            } catch (Exception e) {
                if (running) log.warning("Error RakNet: " + e.getMessage());
            }
        }
    }

    private void handle(DatagramPacket in) throws Exception {
        if (in.getLength() < 1) return;
        ByteBuffer data = ByteBuffer.wrap(in.getData(), 0, in.getLength());
        int id = data.get() & 0xFF;

        if (id == ID_UNCONNECTED_PING || id == ID_UNCONNECTED_PING_OPEN) {
            // [id][long tiempo][16 magic][long guidCliente]
            if (data.remaining() < 8 + 16 + 8) return;
            long time = data.getLong();
            byte[] magic = new byte[16];
            data.get(magic);
            if (!Arrays.equals(magic, MAGIC)) return;

            byte[] pong = buildPong(time);
            socket.send(new DatagramPacket(pong, pong.length, in.getSocketAddress()));
        }
        // Fases siguientes: 0x05/0x07 (Open Connection Request 1/2) para abrir la sesión.
    }

    byte[] buildPong(long time) {
        byte[] text = motd.get().toBedrockString(serverGuid, port).getBytes(StandardCharsets.UTF_8);
        ByteBuffer out = ByteBuffer.allocate(1 + 8 + 8 + 16 + 2 + text.length);
        out.put((byte) ID_UNCONNECTED_PONG);
        out.putLong(time);
        out.putLong(serverGuid);
        out.put(MAGIC);
        out.putShort((short) text.length);
        out.put(text);
        return out.array();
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
