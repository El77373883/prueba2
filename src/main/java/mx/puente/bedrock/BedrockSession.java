package mx.puente.bedrock;

import mx.puente.raknet.RakSession;
import mx.puente.util.Bin;
import mx.puente.util.Zlib;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.logging.Logger;

/** Capa de juego Bedrock encima de RakNet: lotes (0xFE), compresión y paquetes. */
public final class BedrockSession {

    public static final int ID_LOGIN = 1;
    public static final int ID_PLAY_STATUS = 2;
    public static final int ID_DISCONNECT = 5;
    public static final int ID_NETWORK_SETTINGS = 143;
    public static final int ID_REQUEST_NETWORK_SETTINGS = 193;

    private static final int MAX_BATCH = 8 * 1024 * 1024;

    private final RakSession rak;
    private final BedrockListener listener;
    private final Logger log;
    private boolean compression;
    private int protocol = -1;
    private LoginInfo login;

    public BedrockSession(RakSession rak, BedrockListener listener, Logger log) {
        this.rak = rak;
        this.listener = listener;
        this.log = log;
    }

    public int protocol() { return protocol; }
    public LoginInfo login() { return login; }
    public RakSession rak() { return rak; }

    /** Recibe el cuerpo de un mensaje 0xFE (sin el 0xFE). */
    public void handleBatch(byte[] m, int off) throws Exception {
        byte[] data;
        if (compression) {
            int alg = m[off] & 0xFF;
            byte[] rest = Arrays.copyOfRange(m, off + 1, m.length);
            if (alg == 0x00) data = Zlib.inflate(rest, MAX_BATCH);
            else if (alg == 0xFF) data = rest;
            else {
                disconnect("Compresión no soportada (" + alg + ")");
                return;
            }
        } else {
            data = Arrays.copyOfRange(m, off, m.length);
        }

        ByteBuffer b = ByteBuffer.wrap(data);
        while (b.hasRemaining()) {
            int len = Bin.varUInt(b);
            if (len < 0 || len > b.remaining()) throw new IllegalArgumentException("Largo de paquete inválido");
            byte[] p = new byte[len];
            b.get(p);
            ByteBuffer pb = ByteBuffer.wrap(p);
            int header = Bin.varUInt(pb);
            handlePacket(header & 0x3FF, pb);
        }
    }

    private void handlePacket(int id, ByteBuffer b) {
        switch (id) {
            case ID_REQUEST_NETWORK_SETTINGS -> {
                protocol = b.getInt();
                rak.server().setDetectedProtocol(protocol);
                byte[] settings = new Bin.Out()
                        .shLE(1)        // comprimir desde 1 byte
                        .shLE(0)        // algoritmo: zlib
                        .bool(false)    // sin throttle del cliente
                        .b(0)
                        .floatLE(0f)
                        .toArray();
                sendPacket(ID_NETWORK_SETTINGS, settings); // va sin comprimir
                compression = true;                          // desde aquí todo va comprimido
            }
            case ID_LOGIN -> {
                int p = b.getInt();
                if (protocol < 0) protocol = p;
                int len = Bin.varUInt(b);
                if (len < 0 || len > b.remaining()) throw new IllegalArgumentException("Login cortado");
                ByteBuffer jwt = ByteBuffer.wrap(b.array(), b.position(), len).slice();
                String chain = Bin.str(jwt, Bin.intLE(jwt));
                String client = Bin.str(jwt, Bin.intLE(jwt));
                try {
                    login = LoginParser.parse(protocol, chain, client);
                } catch (Exception e) {
                    log.warning("Login Bedrock inválido de " + rak.address() + ": " + e.getMessage());
                    disconnect("No pude leer tu inicio de sesión.");
                    return;
                }
                listener.onLogin(this, login);
            }
            default -> { /* Fases siguientes: más paquetes */ }
        }
    }

    public void sendPacket(int id, byte[] payload) {
        byte[] body = new Bin.Out().varUInt(id).bytes(payload).toArray();
        byte[] batch = new Bin.Out().varUInt(body.length).bytes(body).toArray();
        Bin.Out wire = new Bin.Out().b(0xFE);
        if (compression) wire.b(0x00).bytes(Zlib.deflate(batch));
        else wire.bytes(batch);
        rak.send(wire.toArray());
    }

    /** Muestra un mensaje en la pantalla del jugador y cierra la conexión. */
    public void disconnect(String message) {
        byte[] payload = new Bin.Out()
                .varInt(0)        // motivo: desconocido
                .bool(false)      // sí mostrar pantalla
                .str(message)
                .str(message)     // mensaje filtrado
                .toArray();
        sendPacket(ID_DISCONNECT, payload);
        rak.closeLater(2000);
    }
}
