package mx.puente.raknet;

import mx.puente.bedrock.BedrockSession;
import mx.puente.util.Bin;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Una conexión RakNet con un cliente: frames, ACK/NACK, paquetes divididos
 * y reenvío de lo que se pierda. Todo corre en el hilo de red.
 */
public final class RakSession {

    private static final int RELIABLE_ORDERED = 3;
    private static final int MAX_SPLIT_PARTS = 4096;

    private final RakNetServer server;
    private final InetSocketAddress address;
    private final int mtu;
    private final long clientGuid;

    long lastSeen = System.currentTimeMillis();
    boolean closed;
    private long closeAt = -1;

    private int sendSeq, messageIndex, orderIndex, splitId;
    private final List<Integer> ackQueue = new ArrayList<>();
    private final Map<Integer, Pending> resend = new HashMap<>();
    private final Set<Integer> receivedIndexes = new HashSet<>();
    private int highestIndex = -1;
    private final Map<Integer, byte[][]> splits = new HashMap<>();

    private BedrockSession bedrock;

    private static final class Pending {
        final byte[] frame;
        long sentAt;
        Pending(byte[] frame) { this.frame = frame; }
    }

    RakSession(RakNetServer server, InetSocketAddress address, int mtu, long clientGuid) {
        this.server = server;
        this.address = address;
        this.mtu = mtu;
        this.clientGuid = clientGuid;
    }

    public RakNetServer server() { return server; }
    public InetSocketAddress address() { return address; }
    public long clientGuid() { return clientGuid; }

    // ---------------------------------------------------------------- entrada

    void handleDatagram(ByteBuffer b) throws Exception {
        lastSeen = System.currentTimeMillis();
        int id = b.get() & 0xFF;
        if (id == 0xC0) {                       // ACK: ya llegó, no reenviar
            for (int seq : readRecords(b)) resend.remove(seq);
        } else if (id == 0xA0) {                // NACK: se perdió, reenviar ya
            for (int seq : readRecords(b)) {
                Pending p = resend.remove(seq);
                if (p != null) transmit(p);
            }
        } else if ((id & 0x80) != 0) {          // Frame set
            ackQueue.add(Bin.u24LE(b));
            while (b.hasRemaining()) readFrame(b);
        }
    }

    private static List<Integer> readRecords(ByteBuffer b) {
        List<Integer> out = new ArrayList<>();
        int count = b.getShort() & 0xFFFF;
        for (int i = 0; i < count && b.hasRemaining(); i++) {
            boolean single = b.get() != 0;
            int start = Bin.u24LE(b);
            int end = single ? start : Bin.u24LE(b);
            for (int s = start; s <= end && out.size() < 8192; s++) out.add(s);
        }
        return out;
    }

    private void readFrame(ByteBuffer b) throws Exception {
        int flags = b.get() & 0xFF;
        int reliability = (flags & 0xE0) >>> 5;
        boolean split = (flags & 0x10) != 0;
        int length = ((b.getShort() & 0xFFFF) + 7) / 8;

        int index = -1;
        if (reliability == 2 || reliability == 3 || reliability == 4 || reliability == 6 || reliability == 7) {
            index = Bin.u24LE(b);
        }
        if (reliability == 1 || reliability == 4) Bin.u24LE(b);           // sequence index
        if (reliability == 1 || reliability == 3 || reliability == 4 || reliability == 7) {
            Bin.u24LE(b);                                                    // order index
            b.get();                                                         // order channel
        }

        int splitCount = 0, splitIdIn = 0, splitIndex = 0;
        if (split) {
            splitCount = b.getInt();
            splitIdIn = b.getShort() & 0xFFFF;
            splitIndex = b.getInt();
        }

        if (length > b.remaining()) throw new IllegalArgumentException("Frame cortado");
        byte[] body = new byte[length];
        b.get(body);

        if (index >= 0 && !markReceived(index)) return; // duplicado

        if (!split) {
            handleMessage(body);
            return;
        }
        if (splitCount <= 0 || splitCount > MAX_SPLIT_PARTS || splitIndex < 0 || splitIndex >= splitCount) return;
        final int n = splitCount;
        byte[][] parts = splits.computeIfAbsent(splitIdIn, k -> new byte[n][]);
        if (parts.length != splitCount) return;
        parts[splitIndex] = body;
        int total = 0;
        for (byte[] p : parts) {
            if (p == null) return;
            total += p.length;
        }
        splits.remove(splitIdIn);
        byte[] full = new byte[total];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, full, pos, p.length);
            pos += p.length;
        }
        handleMessage(full);
    }

    private boolean markReceived(int index) {
        if (!receivedIndexes.add(index)) return false;
        if (index > highestIndex) highestIndex = index;
        if (receivedIndexes.size() > 4096) receivedIndexes.removeIf(i -> i < highestIndex - 2048);
        return true;
    }

    private void handleMessage(byte[] m) throws Exception {
        if (m.length == 0) return;
        ByteBuffer b = ByteBuffer.wrap(m, 1, m.length - 1);
        switch (m[0] & 0xFF) {
            case 0x09 -> {                      // Connection Request
                b.getLong();                    // guid
                long time = b.getLong();
                Bin.Out o = new Bin.Out().b(0x10).address(address).sh(0);
                for (int i = 0; i < 20; i++) o.address(RakNetServer.SYSTEM_ADDRESS);
                send(o.l(time).l(System.currentTimeMillis()).toArray());
            }
            case 0x13 -> { /* New Incoming Connection: conexión lista */ }
            case 0x00 -> {                      // Connected Ping -> Pong
                long time = b.getLong();
                send(new Bin.Out().b(0x03).l(time).l(System.currentTimeMillis()).toArray());
            }
            case 0x15 -> closed = true;         // el cliente se fue
            case 0xFE -> {                      // Paquetes de juego Bedrock
                if (bedrock == null) bedrock = new BedrockSession(this, server.listener(), server.log());
                bedrock.handleBatch(m, 1);
            }
            default -> { }
        }
    }

    // ---------------------------------------------------------------- salida

    /** Envía un mensaje confiable y ordenado; lo divide si no cabe en el MTU. */
    public void send(byte[] payload) {
        int max = mtu - 28 - 4 - 20 - 10; // IP/UDP, cabecera datagrama, cabecera frame, split
        int order = orderIndex++;
        if (payload.length <= max) {
            transmit(new Pending(frame(payload, 0, payload.length, order, false, 0, 0, 0)));
            return;
        }
        int count = (payload.length + max - 1) / max;
        int id = splitId++ & 0xFFFF;
        for (int i = 0; i < count; i++) {
            int off = i * max;
            int len = Math.min(max, payload.length - off);
            transmit(new Pending(frame(payload, off, len, order, true, count, id, i)));
        }
    }

    private byte[] frame(byte[] data, int off, int len, int order, boolean split, int count, int id, int index) {
        Bin.Out o = new Bin.Out()
                .b((RELIABLE_ORDERED << 5) | (split ? 0x10 : 0))
                .sh(len * 8)
                .u24LE(messageIndex++)
                .u24LE(order).b(0);
        if (split) o.i(count).sh(id).i(index);
        return o.bytes(data, off, len).toArray();
    }

    private void transmit(Pending p) {
        int seq = sendSeq++ & 0xFFFFFF;
        byte[] datagram = new Bin.Out().b(0x84).u24LE(seq).bytes(p.frame).toArray();
        p.sentAt = System.currentTimeMillis();
        resend.put(seq, p);
        server.sendRaw(datagram, address);
    }

    public void closeLater(long millis) {
        if (closeAt < 0) closeAt = System.currentTimeMillis() + millis;
    }

    void tick(long now) {
        if (!ackQueue.isEmpty()) {
            Bin.Out o = new Bin.Out().b(0xC0).sh(ackQueue.size());
            for (int seq : ackQueue) o.b(1).u24LE(seq);
            server.sendRaw(o.toArray(), address);
            ackQueue.clear();
        }
        if (!resend.isEmpty()) {
            List<Map.Entry<Integer, Pending>> late = new ArrayList<>();
            for (Map.Entry<Integer, Pending> e : resend.entrySet()) {
                if (now - e.getValue().sentAt > 1000) late.add(e);
            }
            for (Map.Entry<Integer, Pending> e : late) {
                resend.remove(e.getKey());
                transmit(e.getValue());
            }
        }
        if (closeAt > 0 && now >= closeAt) {
            send(new byte[]{0x15});
            closed = true;
        }
        if (now - lastSeen > 15000) closed = true;
    }
}
