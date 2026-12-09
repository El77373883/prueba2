package mx.puente.util;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/** Lee el contenido (payload) de un JWT. La verificación de firma llega en la fase 2b. */
public final class Jwt {
    private Jwt() {}

    @SuppressWarnings("unchecked")
    public static Map<String, Object> payload(String jwt) {
        String[] parts = jwt.split("\\.");
        if (parts.length < 2) throw new IllegalArgumentException("JWT inválido");
        String body = parts[1].replace("=", "");
        String json = new String(Base64.getUrlDecoder().decode(body), StandardCharsets.UTF_8);
        Object o = MiniJson.parse(json);
        if (!(o instanceof Map)) throw new IllegalArgumentException("JWT sin objeto JSON");
        return (Map<String, Object>) o;
    }
}
