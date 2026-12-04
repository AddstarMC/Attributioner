package au.com.addstar.attributioner;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Adds and removes attribute modifiers. Modifiers are always added as transient, so they are never
 * written to player data and can't be restored later by a relog or a per-world inventory plugin.
 */
public class AttributeManager {
    public static final String TIMED_NAMESPACE = "attributioner-timed";
    public static final String MANUAL_NAMESPACE = "attributioner-manual";

    private final Attributioner plugin;
    // Expiry server tick for each player's timed modifiers, checked once per tick by sweepTimed()
    private final Map<UUID, Map<Attribute, Long>> timedExpiry = new HashMap<>();
    private BukkitTask sweepTask;

    public AttributeManager(Attributioner plugin) {
        this.plugin = plugin;
    }

    public void applyModifiers(Player player, String regionName) {
        Map<Attribute, AttributeModifier> modifiers = plugin.getRegionModifiers().get(regionName);
        if (modifiers == null) return;

        for (Map.Entry<Attribute, AttributeModifier> entry : modifiers.entrySet()) {
            AttributeInstance instance = player.getAttribute(entry.getKey());
            if (instance != null && instance.getModifier(entry.getValue().getKey()) == null) {
                instance.addTransientModifier(entry.getValue());
                plugin.debugMsg(String.format("Applied %s to %s in region %s",
                        entry.getKey(), player.getName(), regionName));
            }
        }
    }

    public void removeModifiers(Player player, String regionName) {
        Map<Attribute, AttributeModifier> modifiers = plugin.getRegionModifiers().get(regionName);
        if (modifiers == null) return;

        for (Map.Entry<Attribute, AttributeModifier> entry : modifiers.entrySet()) {
            AttributeInstance instance = player.getAttribute(entry.getKey());
            if (instance != null && instance.getModifier(entry.getValue().getKey()) != null) {
                instance.removeModifier(entry.getValue().getKey());
                plugin.debugMsg(String.format("Removed %s from %s in region %s",
                        entry.getKey(), player.getName(), regionName));
            }
        }
    }

    public static Registry<Attribute> attributeRegistry() {
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.ATTRIBUTE);
    }

    /**
     * Looks up an attribute by key, e.g. "scale" or "minecraft:scale".
     *
     * @return the attribute, or null if the name is not a valid key or no such attribute exists
     */
    public static Attribute lookupAttribute(String name) {
        NamespacedKey key = NamespacedKey.fromString(name.toLowerCase(Locale.ROOT));
        return key == null ? null : attributeRegistry().get(key);
    }

    public static NamespacedKey timedKey(Attribute attribute) {
        return new NamespacedKey(TIMED_NAMESPACE, attribute.getKey().getKey());
    }

    public static NamespacedKey manualKey(Attribute attribute) {
        return new NamespacedKey(MANUAL_NAMESPACE, attribute.getKey().getKey());
    }

    /**
     * Applies a modifier that stays until removed by command or the usual join/quit/world change/reload cleanup.
     * Any existing manual modifier for the same attribute on this player is replaced.
     *
     * @return false if the player does not have the attribute
     */
    public boolean applyManualModifier(Player player, Attribute attribute, double amount,
                                       AttributeModifier.Operation operation) {
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance == null) return false;

        NamespacedKey key = manualKey(attribute);
        if (instance.getModifier(key) != null) {
            instance.removeModifier(key);
        }
        instance.addTransientModifier(new AttributeModifier(key, amount, operation));
        plugin.debugMsg(String.format("Applied manual %s %s %s to %s",
                attribute.getKey(), amount, operation, player.getName()));
        return true;
    }

    /**
     * Removes the manual and timed modifiers for one attribute, cancelling any pending timer.
     * Region modifiers are left alone.
     *
     * @return the number of modifiers removed
     */
    public int removeCommandModifiers(Player player, Attribute attribute) {
        cancelTimed(player.getUniqueId(), attribute);
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance == null) return 0;

        int removed = 0;
        for (NamespacedKey key : List.of(manualKey(attribute), timedKey(attribute))) {
            if (instance.getModifier(key) != null) {
                instance.removeModifier(key);
                removed++;
                plugin.debugMsg(String.format("Removed %s from %s", key, player.getName()));
            }
        }
        return removed;
    }

    /**
     * Removes every manual and timed modifier from a player, cancelling any pending timers.
     * Region modifiers are left alone.
     *
     * @return the number of modifiers removed
     */
    public int removeCommandModifiers(Player player) {
        cancelTimed(player.getUniqueId());
        int removed = 0;
        for (Attribute attribute : attributeRegistry()) {
            removed += removeCommandModifiers(player, attribute);
        }
        return removed;
    }

    /**
     * Applies a modifier that is removed after the given number of seconds. Any existing timed
     * modifier for the same attribute on this player is replaced and its timer restarted.
     *
     * @return false if the player does not have the attribute
     */
    public boolean applyTimedModifier(Player player, Attribute attribute, double amount,
                                      AttributeModifier.Operation operation, int seconds) {
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance == null) return false;

        NamespacedKey key = timedKey(attribute);
        if (instance.getModifier(key) != null) {
            instance.removeModifier(key);
        }
        instance.addTransientModifier(new AttributeModifier(key, amount, operation));
        plugin.debugMsg(String.format("Applied timed %s %s %s to %s for %ds",
                attribute.getKey(), amount, operation, player.getName(), seconds));

        timedExpiry.computeIfAbsent(player.getUniqueId(), k -> new HashMap<>())
                .put(attribute, Bukkit.getCurrentTick() + seconds * 20L);
        return true;
    }

    /** Starts the task that removes timed modifiers once their time is up. */
    public void start() {
        sweepTask = Bukkit.getScheduler().runTaskTimer(plugin, this::sweepTimed, 1L, 1L);
    }

    /** Stops the expiry task. */
    public void stop() {
        if (sweepTask != null) {
            sweepTask.cancel();
            sweepTask = null;
        }
    }

    private void sweepTimed() {
        if (timedExpiry.isEmpty()) return;
        long now = Bukkit.getCurrentTick();
        Iterator<Map.Entry<UUID, Map<Attribute, Long>>> players = timedExpiry.entrySet().iterator();
        while (players.hasNext()) {
            Map.Entry<UUID, Map<Attribute, Long>> entry = players.next();
            Player player = Bukkit.getPlayer(entry.getKey());
            Iterator<Map.Entry<Attribute, Long>> timers = entry.getValue().entrySet().iterator();
            while (timers.hasNext()) {
                Map.Entry<Attribute, Long> timer = timers.next();
                if (timer.getValue() <= now) {
                    timers.remove();
                    if (player != null) {
                        removeTimedModifier(player, timer.getKey());
                    }
                }
            }
            if (entry.getValue().isEmpty()) {
                players.remove();
            }
        }
    }

    private void removeTimedModifier(Player player, Attribute attribute) {
        AttributeInstance instance = player.getAttribute(attribute);
        NamespacedKey key = timedKey(attribute);
        if (instance != null && instance.getModifier(key) != null) {
            instance.removeModifier(key);
            plugin.debugMsg(String.format("Removed timed %s from %s", attribute.getKey(), player.getName()));
        }
    }

    private void cancelTimed(UUID uuid, Attribute attribute) {
        Map<Attribute, Long> timers = timedExpiry.get(uuid);
        if (timers == null) return;
        timers.remove(attribute);
        if (timers.isEmpty()) {
            timedExpiry.remove(uuid);
        }
    }

    /** Cancels pending timers for a player without touching their modifiers. */
    public void cancelTimed(UUID uuid) {
        timedExpiry.remove(uuid);
    }

    /** Cancels all pending timers and removes their modifiers from online players. */
    public void clearAllTimed() {
        for (Map.Entry<UUID, Map<Attribute, Long>> entry : timedExpiry.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null) continue;
            for (Attribute attribute : entry.getValue().keySet()) {
                removeTimedModifier(player, attribute);
            }
        }
        timedExpiry.clear();
    }
}
