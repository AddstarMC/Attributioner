package au.com.addstar.attributioner;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class AttributionerCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBCOMMANDS = List.of("regions", "debug", "info", "reload", "timed", "apply", "remove");
    // Selects every online player outside the excluded worlds. Can't collide with a player name.
    private static final String ALL_PLAYERS = "@a";
    private static final String SILENT = "silent";
    private static final List<String> TIMED_USAGE = List.of(
            "<red>Usage: /attributioner timed \\<player|@a> \\<attribute> \\<amount> \\<operation> \\<seconds> [silent]",
            "<red>   or: /attributioner timed \\<player|@a> \\<attribute:amount:operation>[,...] \\<seconds> [silent]");
    private static final String APPLY_USAGE =
            "<red>Usage: /attributioner apply \\<player> \\<attribute> \\<amount> \\<operation>";
    private static final String REMOVE_USAGE =
            "<red>Usage: /attributioner remove \\<player|@a> \\<attribute|all>";
    private static final List<String> HELP = List.of(
            "<yellow>Attributioner commands:",
            "<gold>/attributioner regions</gold> <gray>- List configured region attributes",
            "<gold>/attributioner info \\<player></gold> <gray>- Show a player's Attributioner modifiers",
            "<gold>/attributioner apply \\<player> \\<attribute> \\<amount> \\<operation></gold> <gray>- Apply a modifier until removed",
            "<gold>/attributioner timed \\<player|@a> \\<attribute> \\<amount> \\<operation> \\<seconds> [silent]</gold> <gray>- Apply a modifier for a number of seconds",
            "<gold>/attributioner timed \\<player|@a> \\<attribute:amount:operation>[,...] \\<seconds> [silent]</gold> <gray>- Apply several timed modifiers at once",
            "<gold>/attributioner remove \\<player|@a> \\<attribute|all></gold> <gray>- Remove manual and timed modifiers",
            "<gold>/attributioner reload</gold> <gray>- Reload the config and clear all Attributioner modifiers",
            "<gold>/attributioner debug</gold> <gray>- Toggle debug logging");

    private final Attributioner plugin;
    private final AttributeManager manager;

    public AttributionerCommand(Attributioner plugin, AttributeManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (!sender.hasPermission("attributioner.admin")) {
            sender.sendMessage("\u00a7cYou do not have permission to use this command.");
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("regions")) {
            if (plugin.getRegionModifiers().isEmpty()) {
                sender.sendMessage("\u00a7eNo region attributes configured.");
                return true;
            }

            // List all regions with their attribute modifiers
            for (Map.Entry<String, Map<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier>> entry : plugin.getRegionModifiers().entrySet()) {
                sender.sendMessage("\u00a7aRegion \u00a7f" + entry.getKey());
                for (org.bukkit.attribute.Attribute attr : entry.getValue().keySet()) {
                    sender.sendMessage("  - " + attr);
                }
            }
        } else if (args.length > 0 && args[0].equalsIgnoreCase("debug")) {
            // Toggle debug logging
            plugin.setebugMode(!plugin.isDebugMode());
            sender.sendMessage(plugin.isDebugMode() ? "\u00a7aDebug logging enabled." : "\u00a7eDebug logging disabled.");
        } else if (args.length > 0 && args[0].equalsIgnoreCase("info")) {
            if (args.length < 2) {
                sender.sendMessage("\u00a7cUsage: /attributioner info <player>");
                return true;
            }

            Player target = Bukkit.getPlayer(args[1]);
            if (target == null) {
                sender.sendMessage("\u00a7cPlayer not found.");
                return true;
            }

            sender.sendMessage("\u00a7aCustom modifiers for \u00a7f" + target.getName() + ":");
            boolean found = false;
            for (Attribute attr : AttributeManager.attributeRegistry()) {
                AttributeInstance inst = target.getAttribute(attr);
                if (inst == null) continue;
                for (AttributeModifier mod : inst.getModifiers()) {
                    if (mod.getKey() != null && mod.getKey().getNamespace().startsWith("attributioner-")) {
                        sender.sendMessage("  " + attr + " -> " + mod.getAmount() + " " + mod.getOperation() + " (" + mod.getKey() + ")");
                        found = true;
                    }
                }
            }
            if (!found) {
                sender.sendMessage("  None");
            }
        } else if (args.length > 0 && args[0].equalsIgnoreCase("timed")) {
            handleTimed(sender, args);
        } else if (args.length > 0 && args[0].equalsIgnoreCase("apply")) {
            handleApply(sender, args);
        } else if (args.length > 0 && args[0].equalsIgnoreCase("remove")) {
            handleRemove(sender, args);
        } else if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            // Reload the plugin configuration
            plugin.reloadConfig();
            plugin.loadConfig();
            sender.sendMessage("\u00a7aAttributioner config reloaded.");

            // Clear all attribute modifiers for online players
            manager.clearAllTimed();
            for (Player player : Bukkit.getOnlinePlayers()) {
                plugin.clearAttrModifiers(player);
            }
        } else {
            HELP.forEach(sender::sendRichMessage);
        }
        return true;
    }

    private record Spec(Attribute attribute, double amount, AttributeModifier.Operation operation) {
        String describe() {
            return attribute.getKey().asString() + " " + amount + " " + operation.name();
        }
    }

    private void handleTimed(CommandSender sender, String[] args) {
        boolean silent = args.length > 1 && args[args.length - 1].equalsIgnoreCase(SILENT);
        int length = silent ? args.length - 1 : args.length;
        if (length != 6 && length != 4) {
            TIMED_USAGE.forEach(sender::sendRichMessage);
            return;
        }

        boolean allPlayers = args[1].equalsIgnoreCase(ALL_PLAYERS);
        List<Player> targets;
        if (allPlayers) {
            targets = Bukkit.getOnlinePlayers().stream()
                    .filter(player -> !plugin.isTimedAllExcluded(player.getWorld()))
                    .map(Player.class::cast)
                    .toList();
        } else {
            Player target = parsePlayer(sender, args[1]);
            if (target == null) return;
            targets = List.of(target);
        }

        List<Spec> specs;
        if (length == 6) {
            Spec spec = parseSpec(sender, args[2], args[3], args[4]);
            if (spec == null) return;
            specs = List.of(spec);
        } else {
            specs = parseSpecList(sender, args[2]);
            if (specs == null) return;
        }

        String secondsArg = args[length - 1];
        int seconds;
        try {
            seconds = Integer.parseInt(secondsArg);
        } catch (NumberFormatException e) {
            seconds = 0;
        }
        if (seconds <= 0) {
            sender.sendRichMessage("<red>Seconds must be a whole number greater than 0: <value>",
                    Placeholder.unparsed("value", secondsArg));
            return;
        }

        // Check everything up front so a bad entry applies nothing
        for (Player target : targets) {
            for (Spec spec : specs) {
                if (target.getAttribute(spec.attribute()) == null) {
                    sendMissingAttribute(sender, target, spec.attribute());
                    return;
                }
            }
        }

        if (targets.isEmpty()) {
            if (!silent) {
                sender.sendRichMessage("<yellow>No players to apply to.");
            }
            return;
        }

        for (Player target : targets) {
            for (Spec spec : specs) {
                manager.applyTimedModifier(target, spec.attribute(), spec.amount(), spec.operation(), seconds);
            }
        }
        if (silent) return;

        String specText = String.join(", ", specs.stream().map(Spec::describe).toList());
        if (allPlayers) {
            sender.sendRichMessage("<green>Applied <specs> to <count> player(s) for <seconds>s.",
                    Placeholder.unparsed("specs", specText),
                    Placeholder.unparsed("count", Integer.toString(targets.size())),
                    Placeholder.unparsed("seconds", Integer.toString(seconds)));
        } else {
            sender.sendRichMessage("<green>Applied <specs> to <aqua><name></aqua> for <seconds>s.",
                    Placeholder.unparsed("specs", specText),
                    Placeholder.unparsed("name", targets.getFirst().getName()),
                    Placeholder.unparsed("seconds", Integer.toString(seconds)));
        }
    }

    private static Spec parseSpec(CommandSender sender, String attributeArg, String amountArg, String operationArg) {
        Attribute attribute = parseAttribute(sender, attributeArg);
        if (attribute == null) return null;
        Double amount = parseAmount(sender, amountArg);
        if (amount == null) return null;
        AttributeModifier.Operation operation = parseOperation(sender, operationArg);
        if (operation == null) return null;
        return new Spec(attribute, amount, operation);
    }

    /**
     * Parses comma-separated attribute:amount:operation entries. The attribute may itself be
     * namespaced (minecraft:scale:0.5:ADD_SCALAR), so amount and operation are taken from the right.
     *
     * @return the entries, or null after reporting the first bad one
     */
    private static List<Spec> parseSpecList(CommandSender sender, String value) {
        List<Spec> specs = new ArrayList<>();
        Set<Attribute> seen = new HashSet<>();
        for (String entry : value.split(",", -1)) {
            int opSep = entry.lastIndexOf(':');
            int amountSep = opSep <= 0 ? -1 : entry.lastIndexOf(':', opSep - 1);
            if (amountSep <= 0) {
                sender.sendRichMessage("<red>Invalid entry <value>, expected attribute:amount:operation",
                        Placeholder.unparsed("value", entry));
                return null;
            }
            Spec spec = parseSpec(sender, entry.substring(0, amountSep),
                    entry.substring(amountSep + 1, opSep), entry.substring(opSep + 1));
            if (spec == null) return null;
            if (!seen.add(spec.attribute())) {
                sender.sendRichMessage("<red>Attribute <attribute> is listed more than once.",
                        Placeholder.unparsed("attribute", spec.attribute().getKey().asString()));
                return null;
            }
            specs.add(spec);
        }
        return specs;
    }

    private void handleApply(CommandSender sender, String[] args) {
        if (args.length != 5) {
            sender.sendRichMessage(APPLY_USAGE);
            return;
        }

        Player target = parsePlayer(sender, args[1]);
        if (target == null) return;
        Attribute attribute = parseAttribute(sender, args[2]);
        if (attribute == null) return;
        Double amount = parseAmount(sender, args[3]);
        if (amount == null) return;
        AttributeModifier.Operation operation = parseOperation(sender, args[4]);
        if (operation == null) return;

        if (!manager.applyManualModifier(target, attribute, amount, operation)) {
            sendMissingAttribute(sender, target, attribute);
            return;
        }

        sender.sendRichMessage("<green>Applied <attribute> <amount> <operation> to <aqua><name></aqua> until removed.",
                Placeholder.unparsed("attribute", attribute.getKey().asString()),
                Placeholder.unparsed("amount", Double.toString(amount)),
                Placeholder.unparsed("operation", operation.name()),
                Placeholder.unparsed("name", target.getName()));
    }

    private void handleRemove(CommandSender sender, String[] args) {
        if (args.length != 3) {
            sender.sendRichMessage(REMOVE_USAGE);
            return;
        }

        boolean allPlayers = args[1].equalsIgnoreCase(ALL_PLAYERS);
        List<Player> targets;
        if (allPlayers) {
            targets = List.copyOf(Bukkit.getOnlinePlayers());
        } else {
            Player target = parsePlayer(sender, args[1]);
            if (target == null) return;
            targets = List.of(target);
        }

        Attribute attribute = null;
        String what = "manual or timed modifiers";
        if (!args[2].equalsIgnoreCase("all")) {
            attribute = parseAttribute(sender, args[2]);
            if (attribute == null) return;
            what = "manual or timed " + attribute.getKey().asString() + " modifiers";
        }

        int removed = 0;
        for (Player target : targets) {
            removed += attribute == null
                    ? manager.removeCommandModifiers(target)
                    : manager.removeCommandModifiers(target, attribute);
        }

        if (allPlayers) {
            if (removed == 0) {
                sender.sendRichMessage("<yellow>No online player has <what>.",
                        Placeholder.unparsed("what", what));
            } else {
                sender.sendRichMessage("<green>Removed <count> modifier(s) from online players.",
                        Placeholder.unparsed("count", Integer.toString(removed)));
            }
        } else if (removed == 0) {
            sender.sendRichMessage("<yellow><aqua><name></aqua> has no <what>.",
                    Placeholder.unparsed("name", targets.getFirst().getName()),
                    Placeholder.unparsed("what", what));
        } else {
            sender.sendRichMessage("<green>Removed <count> modifier(s) from <aqua><name></aqua>.",
                    Placeholder.unparsed("count", Integer.toString(removed)),
                    Placeholder.unparsed("name", targets.getFirst().getName()));
        }
    }

    private static Player parsePlayer(CommandSender sender, String name) {
        Player target = Bukkit.getPlayerExact(name);
        if (target == null) {
            sender.sendRichMessage("<red>Player <aqua><name></aqua> is not online.",
                    Placeholder.unparsed("name", name));
        }
        return target;
    }

    private static Attribute parseAttribute(CommandSender sender, String name) {
        Attribute attribute = AttributeManager.lookupAttribute(name);
        if (attribute == null) {
            sender.sendRichMessage("<red>Unknown attribute: <value>",
                    Placeholder.unparsed("value", name));
        }
        return attribute;
    }

    private static Double parseAmount(CommandSender sender, String value) {
        double amount;
        try {
            amount = Double.parseDouble(value);
        } catch (NumberFormatException e) {
            amount = Double.NaN;
        }
        if (!Double.isFinite(amount)) {
            sender.sendRichMessage("<red>Amount must be a number: <value>",
                    Placeholder.unparsed("value", value));
            return null;
        }
        return amount;
    }

    private static AttributeModifier.Operation parseOperation(CommandSender sender, String value) {
        try {
            return AttributeModifier.Operation.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            sender.sendRichMessage("<red>Unknown operation: <value>. Valid operations: <valid>",
                    Placeholder.unparsed("value", value),
                    Placeholder.unparsed("valid", String.join(", ", operationNames())));
            return null;
        }
    }

    private static void sendMissingAttribute(CommandSender sender, Player target, Attribute attribute) {
        sender.sendRichMessage("<red><aqua><name></aqua> does not have the attribute <attribute>.",
                Placeholder.unparsed("name", target.getName()),
                Placeholder.unparsed("attribute", attribute.getKey().asString()));
    }

    private static String shortName(NamespacedKey key) {
        return key.getNamespace().equals(NamespacedKey.MINECRAFT) ? key.getKey() : key.asString();
    }

    private static List<String> attributeNames() {
        return AttributeManager.attributeRegistry().keyStream()
                .map(AttributionerCommand::shortName)
                .sorted()
                .toList();
    }

    /** Completes the last entry of an attribute:amount:operation list, keeping the earlier entries. */
    private static List<String> completeSpecList(String token) {
        int entryStart = token.lastIndexOf(',') + 1;
        String prefix = token.substring(0, entryStart);
        String entry = token.substring(entryStart);
        int colons = (int) entry.chars().filter(c -> c == ':').count();

        List<String> candidates;
        if (colons == 0) {
            candidates = attributeNames().stream().map(name -> prefix + name + ":").toList();
        } else if (colons >= 2 && isNumber(entry.substring(entry.lastIndexOf(':', entry.lastIndexOf(':') - 1) + 1,
                entry.lastIndexOf(':')))) {
            String head = prefix + entry.substring(0, entry.lastIndexOf(':') + 1);
            candidates = operationNames().stream().map(op -> head + op).toList();
        } else {
            return Collections.emptyList();
        }
        return StringUtil.copyPartialMatches(token, candidates, new ArrayList<>());
    }

    private static boolean isNumber(String value) {
        try {
            Double.parseDouble(value);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static List<String> operationNames() {
        return Arrays.stream(AttributeModifier.Operation.values()).map(Enum::name).toList();
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (!sender.hasPermission("attributioner.admin")) {
            return Collections.emptyList();
        }
        if (args.length == 1) {
            return StringUtil.copyPartialMatches(args[0], SUBCOMMANDS, new ArrayList<>());
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2 && List.of("info", "timed", "apply", "remove").contains(sub)) {
            List<String> names = new ArrayList<>(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
            if (sub.equals("timed") || sub.equals("remove")) {
                names.add(ALL_PLAYERS);
            }
            return StringUtil.copyPartialMatches(args[1], names, new ArrayList<>());
        }
        if (sub.equals("timed")) {
            if (args.length == 3 && args[2].contains(":")) {
                return completeSpecList(args[2]);
            }
            // attribute:amount:operation list form, rather than a namespaced attribute like minecraft:scale
            boolean list = args.length > 3 && args[2].contains(":") && AttributeManager.lookupAttribute(args[2]) == null;
            if (list && args.length == 5 || !list && args.length == 7) {
                return StringUtil.copyPartialMatches(args[args.length - 1], List.of(SILENT), new ArrayList<>());
            }
            if (list) {
                return Collections.emptyList();
            }
        }
        if (sub.equals("timed") || sub.equals("apply")) {
            if (args.length == 3) {
                return StringUtil.copyPartialMatches(args[2], attributeNames(), new ArrayList<>());
            }
            if (args.length == 5) {
                return StringUtil.copyPartialMatches(args[4], operationNames(), new ArrayList<>());
            }
        }
        if (sub.equals("remove") && args.length == 3) {
            // Only suggest attributes the player (or any online player, for @a) actually has manual or timed modifiers on
            Set<String> options = new LinkedHashSet<>();
            options.add("all");
            List<Player> targets;
            if (args[1].equalsIgnoreCase(ALL_PLAYERS)) {
                targets = List.copyOf(Bukkit.getOnlinePlayers());
            } else {
                Player target = Bukkit.getPlayerExact(args[1]);
                targets = target == null ? List.of() : List.of(target);
            }
            for (Player target : targets) {
                for (Attribute attribute : AttributeManager.attributeRegistry()) {
                    AttributeInstance instance = target.getAttribute(attribute);
                    if (instance != null && (instance.getModifier(AttributeManager.manualKey(attribute)) != null
                            || instance.getModifier(AttributeManager.timedKey(attribute)) != null)) {
                        options.add(shortName(attribute.getKey()));
                    }
                }
            }
            return StringUtil.copyPartialMatches(args[2], options, new ArrayList<>());
        }
        return Collections.emptyList();
    }
}

