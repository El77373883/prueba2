package mx.puente.bedrock;

import mx.puente.util.Jwt;
import mx.puente.util.MiniJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lee el Login de Bedrock. Soporta el formato clásico ({"chain":[...]})
 * y el nuevo ({"AuthenticationType", "Certificate", "Token"}).
 */
final class LoginParser {
    private LoginParser() {}

    private static final String[] DEVICES = {
            "Desconocido", "Android", "iOS", "macOS", "FireOS", "GearVR", "HoloLens",
            "Windows", "Windows (Win32)", "Servidor", "tvOS", "PlayStation", "Switch",
            "Xbox", "Windows Phone", "Linux"
    };

    static LoginInfo parse(int protocol, String chainJson, String clientJwt) {
        Map<?, ?> root = (Map<?, ?>) MiniJson.parse(chainJson);

        Object chain = root.get("chain");
        if (chain == null && root.get("Certificate") instanceof String cert && !cert.isEmpty()) {
            if (MiniJson.parse(cert) instanceof Map<?, ?> cm) chain = cm.get("chain");
        }

        List<String> jwts = new ArrayList<>();
        if (chain instanceof List<?> l) for (Object o : l) if (o instanceof String s) jwts.add(s);

        String name = null, xuid = "", identity = null;
        for (String j : jwts) {
            if (Jwt.payload(j).get("extraData") instanceof Map<?, ?> ed) {
                name = text(ed.get("displayName"));
                xuid = text(ed.get("XUID"));
                identity = text(ed.get("identity"));
            }
        }

        if (name == null && root.get("Token") instanceof String token && !token.isEmpty()) {
            Map<String, Object> t = Jwt.payload(token);
            name = text(t.get("xname"));
            xuid = text(t.get("xid"));
        }

        Map<String, Object> client = Jwt.payload(clientJwt);
        if (name == null || name.isEmpty()) name = text(client.get("ThirdPartyName"));

        String device = DEVICES[0];
        if (client.get("DeviceOS") instanceof Number n && n.intValue() >= 0 && n.intValue() < DEVICES.length) {
            device = DEVICES[n.intValue()];
        }

        return new LoginInfo(name, xuid == null ? "" : xuid, identity, device,
                text(client.get("GameVersion")), protocol, false);
    }

    private static String text(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
