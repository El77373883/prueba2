package mx.puente;

import mx.puente.raknet.RakNetServer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * PuenteBedrock: deja que jugadores de Bedrock vean y (en fases siguientes)
 * entren a un servidor Java, sin Geyser, sin Floodgate y sin librerías externas.
 */
public final class PuenteBedrock extends JavaPlugin {

    private RakNetServer raknet;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        FileConfiguration c = getConfig();
        int port = c.getInt("puerto-bedrock", 19132);

        raknet = new RakNetServer(port, () -> new RakNetServer.MotdInfo(
                color(c.getString("motd.linea1", "Mi Servidor")),
                color(c.getString("motd.linea2", "Java + Bedrock")),
                c.getInt("protocolo-bedrock", 0),
                c.getString("version-bedrock", "26.62"),
                Bukkit.getOnlinePlayers().size(),
                Bukkit.getMaxPlayers(),
                "Survival"
        ), getLogger());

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

    private static String color(String s) {
        // Bedrock usa los mismos códigos § que Java.
        return ChatColor.translateAlternateColorCodes('&', s);
    }
}
