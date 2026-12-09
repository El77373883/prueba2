package mx.puente.bedrock;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Datos del jugador Bedrock leídos del paquete Login.
 * Esto es la parte "tipo Floodgate": identidad Xbox sin cuenta de Java.
 */
public record LoginInfo(String name, String xuid, String identity, String device,
                        String gameVersion, int protocol, boolean verified) {

    /** UUID estable para Java, basado en el XUID de Xbox (mismo formato que usa Floodgate). */
    public UUID javaUuid() {
        if (xuid != null && !xuid.isEmpty()) {
            try {
                return new UUID(0L, Long.parseLong(xuid));
            } catch (NumberFormatException ignored) { }
        }
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + javaName()).getBytes(StandardCharsets.UTF_8));
    }

    /** Nombre para Java: prefijo "." para no chocar con cuentas Java, máximo 16 caracteres. */
    public String javaName(String prefix) {
        String n = prefix + (name == null ? "Bedrock" : name.replace(' ', '_'));
        return n.length() > 16 ? n.substring(0, 16) : n;
    }

    public String javaName() {
        return javaName(".");
    }
}
