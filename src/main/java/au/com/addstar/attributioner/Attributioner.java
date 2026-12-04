package au.com.addstar.attributioner;

import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;
import java.util.logging.Level;

// WorldGuard region polling
import au.com.addstar.attributioner.RegionListener;

public class Attributioner extends JavaPlugin implements Listener {
    private final Map<String, Map<Attribute, AttributeModifier>> regionModifiers = new HashMap<>();
    private final Set<String> timedAllExcludedWorlds = new HashSet<>();
    private boolean debugMode = false;
    private RegionListener regionListener;
    private AttributeManager attributeManager;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadConfig();

        AttributeManager manager = new AttributeManager(this);
        this.attributeManager = manager;
        manager.start();
        getServer().getPluginManager().registerEvents(this, this);
        AttributionerCommand command = new AttributionerCommand(this, manager);
        getCommand("attributioner").setExecutor(command);
        getCommand("attributioner").setTabCompleter(command);

        RegionListener listener = new RegionListener(this, manager, 20L);
        getServer().getPluginManager().registerEvents(listener, this);
        listener.start();
        this.regionListener = listener;
    }

    @Override
    public void onDisable() {
        if (regionListener != null) {
            regionListener.stop();
        }
        if (attributeManager != null) {
            attributeManager.stop();
            attributeManager.clearAllTimed();
        }
    }

    public boolean isDebugMode() {
        return debugMode;
    }

    public void setebugMode(boolean debug) {
        debugMode = debug;
    }

    public void debugMsg(String message) {
        if (debugMode) {
            getLogger().info("[DEBUG] " + message);
        }
    }

    public void loadConfig() {
        regionModifiers.clear();

        timedAllExcludedWorlds.clear();
        for (String world : getConfig().getStringList("timed-all-excluded-worlds")) {
            timedAllExcludedWorlds.add(world.toLowerCase(Locale.ROOT));
        }

        ConfigurationSection regions = getConfig().getConfigurationSection("regions");
        if (regions == null) {
            return;
        }

        for (String regionName : regions.getKeys(false)) {
            ConfigurationSection section = regions.getConfigurationSection(regionName);
            if (section == null) continue;

            Map<Attribute, AttributeModifier> modifiers = new HashMap<>();

            for (String attrName : section.getKeys(false)) {
                Attribute attribute = AttributeManager.lookupAttribute(attrName);
                if (attribute == null) {
                    getLogger().warning("Invalid attribute name: " + attrName + " in region " + regionName);
                    continue;
                }
                try {
                    double amount = section.getDouble(attrName + ".amount");
                    String opStr = section.getString(attrName + ".operation");
                    AttributeModifier.Operation op = AttributeModifier.Operation.valueOf(opStr);

                    NamespacedKey modKey = new NamespacedKey("attributioner-" + regionName.toLowerCase(), attribute.getKey().getKey());
                    AttributeModifier modifier = new AttributeModifier(
                            modKey,
                            amount,
                            op
                    );
                    modifiers.put(attribute, modifier);
                } catch (IllegalArgumentException e) {
                    getLogger().warning("Invalid modifier for " + attrName + " in region " + regionName + ": " + e.getMessage());
                }
            }

            if (!modifiers.isEmpty()) {
                regionModifiers.put(regionName, modifiers);
            }
        }
    }

    public Map<String, Map<Attribute, AttributeModifier>> getRegionModifiers() {
        return regionModifiers;
    }

    /** Whether players in this world are skipped by the all-players target of the timed command. */
    public boolean isTimedAllExcluded(World world) {
        return timedAllExcludedWorlds.contains(world.getName().toLowerCase(Locale.ROOT));
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        clearAttrModifiers(event.getPlayer());
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        attributeManager.cancelTimed(event.getPlayer().getUniqueId());
        clearAttrModifiers(event.getPlayer());
    }

    /**
     * Modifiers don't carry over between worlds. Per-world inventory plugins such as MyWorlds can also
     * bring back old permanent modifiers from saved player data on a world change, so clear everything
     * once they have finished, then apply the modifiers for the regions the player is now in.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        // MyWorlds loads at MONITOR too, so wait a tick rather than depend on listener order
        getServer().getScheduler().runTask(this, () -> {
            if (!player.isOnline()) return;
            attributeManager.cancelTimed(player.getUniqueId());
            clearAttrModifiers(player);
            regionListener.refreshPlayer(player);
        });
    }

    public void clearAttrModifiers(Player player) {
        debugMsg("Clearing custom modifiers for " + player.getName());
        for (Attribute attribute : AttributeManager.attributeRegistry()) {
            AttributeInstance instance = player.getAttribute(attribute);
            if (instance == null) continue;
            for (AttributeModifier modifier : instance.getModifiers()) {
                if (modifier.getKey() != null && modifier.getKey().getNamespace().startsWith("attributioner-")) {
                    instance.removeModifier(modifier);
                    debugMsg("Removed " + attribute + " modifier " + modifier.getKey() + " for player " + player.getName());
                }
            }
        }
    }
}
