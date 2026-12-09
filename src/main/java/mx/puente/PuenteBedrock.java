package mx.puente;

import mx.puente.bedrock.BedrockListener;
import mx.puente.bedrock.BedrockSession;
import mx.puente.bedrock.LoginInfo;
import mx.puente.raknet.RakNetServer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * PuenteBedrock: une Java y Bedrock en un solo plugin propio,
 * sin Geyser, sin Floodgate y sin librerías externas.
 */
public final class PuenteBedrock extends JavaPlugin implements BedrockListener {

    private RakNetServer raknet;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        FileConfiguration c = getConfig();
        int port = c.getInt("puerto-bedrock", 19132);

        raknet = new RakNetServer(port, () -> {
            int proto = c.getInt("protocolo-bedrock", 0);
            if (proto <= 0) proto = Math.max(raknet.detectedProtocol(), 0);
            return new RakNetServer.MotdInfo(
                    color(c.getString("motd.linea1", "Mi Servidor")),
                    color(c.getString("motd.linea2", "Java + Bedrock")),
                    proto,
                    c.getString("version-bedrock", "26.62"),
                    Bukkit.getOnlinePlayers().size(),
                    Bukkit.getMaxPlayers(),
                    "Survival");
        }, this, getLogger());

        try {
            raknet.start();
        } catch (Exception e) {
            getLogger().severe("No pude abrir el puerto UDP " + port + ": " + e.getMessage());
        }
    }

    @Override
    public void onDisable() {
        if (raknet != null) raknet.stop();
    }

    @Override
    public void onLogin(BedrockSession session, LoginInfo info) {
        String prefix = getConfig().getString("prefijo-bedrock", ".");
        getLogger().info("Bedrock conectado: " + info.name()
                + " | XUID " + info.xuid()
                + " | " + info.device()
                + " | v" + info.gameVersion()
                + " | protocolo " + info.protocol()
                + " | Java: " + info.javaName(prefix) + " " + info.javaUuid());

        // Fase 3 pendiente: todavía no podemos mandar el mundo, así que mostramos un mensaje.
        String msg = getConfig().getString("mensaje-fase2",
                "&a¡Hola %nombre%!\n&fTu cuenta Xbox fue reconocida.\n&eEl mundo llega en la fase 3.");
        session.disconnect(color(msg
                .replace("%nombre%", info.name() == null ? "" : info.name())
                .replace("%dispositivo%", info.device())
                .replace("%uuid%", info.javaUuid().toString())));
    }

    private static String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }
}
