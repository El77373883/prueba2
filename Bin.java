package mx.puente.util;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Lectura/escritura binaria para RakNet y Bedrock (sin librerías). */
public final class Bin {
    private Bin() {}

    public static int u24LE(ByteBuffer b) {
        return (b.get() & 0xFF) | ((b.get() & 0xFF) << 8) | ((b.get() & 0xFF) << 16);
    }

    public static int intLE(ByteBuffer b) {
        return Integer.reverseBytes(b.getInt());
    }

    public static int varUInt(ByteBuffer b) {
        int v = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int x = b.get() & 0xFF;
            v |= (x & 0x7F) << shift;
            if ((x & 0x80) == 0) return v;
        }
        throw new IllegalArgumentException("VarInt demasiado largo");
    }

    public static String str(ByteBuffer b, int len) {
        if (len < 0 || len > b.remaining()) throw new IllegalArgumentException("Texto de largo inválido: " + len);
        byte[] s = new byte[len];
        b.get(s);
        return new String(s, StandardCharsets.UTF_8);
    }

    public static InetSocketAddress address(ByteBuffer b) throws UnknownHostException {
        int version = b.get();
        if (version == 4) {
            byte[] ip = new byte[4];
            for (int i = 0; i < 4; i++) ip[i] = (byte) ~b.get();
            int port = b.getShort() & 0xFFFF;
            return new InetSocketAddress(InetAddress.getByAddress(ip), port);
        }
        b.getShort(); // familia
        int port = b.getShort() & 0xFFFF;
        b.getInt(); // flow info
        byte[] ip = new byte[16];
        b.get(ip);
        b.getInt(); // scope id
        return new InetSocketAddress(InetAddress.getByAddress(ip), port);
    }

    /** Escritor que crece solo. Big-endian salvo los métodos *LE. */
    public static final class Out {
        private final ByteArrayOutputStream o = new ByteArrayOutputStream(64);

        public Out b(int v) { o.write(v); return this; }
        public Out bool(boolean v) { return b(v ? 1 : 0); }
        public Out sh(int v) { return b(v >>> 8).b(v); }
        public Out shLE(int v) { return b(v).b(v >>> 8); }
        public Out i(int v) { return b(v >>> 24).b(v >>> 16).b(v >>> 8).b(v); }
        public Out iLE(int v) { return b(v).b(v >>> 8).b(v >>> 16).b(v >>> 24); }
        public Out l(long v) { for (int s = 56; s >= 0; s -= 8) o.write((int) (v >>> s)); return this; }
        public Out u24LE(int v) { return b(v).b(v >>> 8).b(v >>> 16); }
        public Out floatLE(float f) { return iLE(Float.floatToIntBits(f)); }
        public Out bytes(byte[] a) { o.write(a, 0, a.length); return this; }
        public Out bytes(byte[] a, int off, int len) { o.write(a, off, len); return this; }

        public Out varUInt(int v) {
            while ((v & ~0x7F) != 0) { o.write((v & 0x7F) | 0x80); v >>>= 7; }
            o.write(v);
            return this;
        }

        /** VarInt con signo (zigzag), como usa Bedrock. */
        public Out varInt(int v) { return varUInt((v << 1) ^ (v >> 31)); }

        public Out str(String s) {
            byte[] a = s.getBytes(StandardCharsets.UTF_8);
            return varUInt(a.length).bytes(a);
        }

        public Out address(InetSocketAddress a) {
            byte[] ip = a.getAddress().getAddress();
            if (ip.length == 4) {
                b(4);
                for (byte x : ip) b(~x & 0xFF);
                sh(a.getPort());
            } else {
                b(6).shLE(10).sh(a.getPort()).i(0).bytes(ip).i(0);
            }
            return this;
        }

        public int size() { return o.size(); }
        public byte[] toArray() { return o.toByteArray(); }
    }
}
