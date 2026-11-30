package org.broken.arrow.library.menu.display;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import java.lang.reflect.Method;
import java.util.UUID;

/** Optional local Geyser/Floodgate discovery without linking absent plugin classes. */
public final class DisplayClientDetector {
    /** Client classification; UNKNOWN means a present integration could not classify the viewer. */
    public enum Platform { JAVA, BEDROCK, UNKNOWN, NO_LOCAL_BRIDGE }

    /** Prevents utility instantiation. */
    private DisplayClientDetector() { }

    /**
     * Checks local bridges using their documented API, without guessing from names or UUIDs.
     * @param viewer Java-side viewer UUID
     * @return detected platform, NO_LOCAL_BRIDGE when absent, or UNKNOWN on detector failure
     */
    public static Platform detect(UUID viewer) {
        boolean detected = false;
        boolean failed = false;
        for (Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            String name = plugin.getName();
            boolean floodgate = name.equalsIgnoreCase("floodgate");
            if (!floodgate && !name.equalsIgnoreCase("Geyser-Spigot") && !name.equalsIgnoreCase("Geyser")) continue;
            if (!plugin.isEnabled()) { failed = true; continue; }
            try {
                ClassLoader loader = plugin.getClass().getClassLoader();
                Class<?> apiType = Class.forName(floodgate ? "org.geysermc.floodgate.api.FloodgateApi" : "org.geysermc.geyser.api.GeyserApi", true, loader);
                Object api = apiType.getMethod(floodgate ? "getInstance" : "api").invoke(null);
                Method check = apiType.getMethod(floodgate ? "isFloodgatePlayer" : "isBedrockPlayer", UUID.class);
                Object result = check.invoke(api, viewer);
                if (Boolean.TRUE.equals(result)) return Platform.BEDROCK;
                if (Boolean.FALSE.equals(result)) detected = true;
                else failed = true;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                failed = true;
            }
        }
        return failed ? Platform.UNKNOWN : detected ? Platform.JAVA : Platform.NO_LOCAL_BRIDGE;
    }
}
