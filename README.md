# Attributioner

Attributioner is a Paper plugin that manages player attributes. It applies attribute modifiers when players enter or leave configured WorldGuard regions and also supports manually assigned attributes for integration with other plugins or systems.

## Features

- Apply attribute modifiers based on WorldGuard regions.
- Attributes added by regions use namespaced keys in the format `attributioner-<region>` to avoid conflicts.
- Manual attribute management API via `AttributeManager` for use by other plugins.
- `/attributioner reload` command reloads the configuration and clears all Attributioner modifiers from online players. Region modifiers are applied again the next time a player enters the region.
- `/attributioner regions` lists all regions and their configured attributes for quick debugging.
- `/attributioner debug` toggles debug logging on or off.
- `/attributioner info <player>` shows all custom attribute modifiers applied to the given player.
- `/attributioner timed ...` applies one or more modifiers to a player, or to every online player, for a set number of seconds (see [Timed modifiers](#timed-modifiers)). It can run silently, for automated callers such as boosters (see [Automation](#automation)).
- `/attributioner apply ...` and `/attributioner remove ...` add and remove modifiers on a player by hand (see [Manual modifiers](#manual-modifiers)).
- Automatically monitors online players every second to detect WorldGuard region changes.
- Modifiers are never saved to player data, and are removed when a player changes world, so they can't persist between logins or worlds (see [Persistence](#persistence)).

## Commands

| Command | Description |
|---|---|
| `/attributioner regions` | Lists all configured regions and their attributes. |
| `/attributioner debug` | Toggles debug logging. |
| `/attributioner info <player>` | Shows all `attributioner-*` modifiers on a player. |
| `/attributioner reload` | Reloads `config.yml`, cancels all timed modifiers and removes every `attributioner-*` modifier from online players. |
| `/attributioner timed <player\|@a> <attribute> <amount> <operation> <seconds> [silent]` | Applies a modifier and removes it after `<seconds>`. |
| `/attributioner timed <player\|@a> <attribute:amount:operation>[,...] <seconds> [silent]` | Applies several modifiers at once and removes each after `<seconds>`. |
| `/attributioner apply <player> <attribute> <amount> <operation>` | Applies a modifier to a player until it is removed. |
| `/attributioner remove <player\|@a> <attribute\|all>` | Removes the manual and timed modifiers for one attribute, or all of them, from a player or from every online player. |

Running `/attributioner` with no arguments, or with an unknown subcommand, lists every subcommand and its syntax. All commands can be run from the console and over RCON. Tab completion is available for subcommands, player names, `@a`, attributes (including inside an `attribute:amount:operation` list), operations and `silent`.

## Permissions

| Permission | Description |
|---|---|
| `attributioner.admin` | Required for every `/attributioner` subcommand and its tab completion. |

`attributioner.admin` defaults to op. The console and RCON have all permissions.

## Timed modifiers

```
/attributioner timed <player|@a> <attribute> <amount> <operation> <seconds> [silent]
/attributioner timed <player|@a> <attribute:amount:operation>[,<attribute:amount:operation>...] <seconds> [silent]

/attributioner timed add5tar scale -0.5 ADD_SCALAR 20
/attributioner timed @a movement_speed:0.2:MULTIPLY_SCALAR_1,jump_strength:0.1:ADD_NUMBER 5 silent
```

- `<player>` must be online and is matched by exact name.
- `@a` targets every online player except those in a world listed in `timed-all-excluded-worlds` (see [Configuration](#configuration)). It can't clash with a player name, since names can't contain `@`. If nobody is online, or everyone online is in an excluded world, the command does nothing and is not treated as an error. A player who moves into an excluded world loses any modifier they already have, as with any world change.
- `<attribute>` is looked up in Paper's attribute registry and accepts either `scale` or `minecraft:scale`.
- `<amount>` is any finite number.
- `<operation>` is one of `ADD_NUMBER`, `ADD_SCALAR` or `MULTIPLY_SCALAR_1`.
- `<seconds>` is a whole number greater than 0.
- `silent`, as the last argument, suppresses the success message. Errors such as an unknown attribute, an offline player or a bad number are still reported.

The second form takes a comma-separated list of `attribute:amount:operation` entries with no spaces. Namespaced attributes work there too (`minecraft:scale:0.5:ADD_SCALAR`). Every entry is checked before anything is applied, so if one entry is bad the error is reported and no modifier is applied to anyone. Listing the same attribute twice is an error.

Each attribute in either form behaves the same way. The modifier uses the key `attributioner-timed:<attribute>` (for example `attributioner-timed:scale`) and is removed once the time is up. Running the command again for the same player and attribute replaces the existing modifier and restarts the timer, so repeated triggers extend the effect rather than stacking. Different attributes have independent timers.

Expiry times are kept in memory and checked by a single task that runs once per tick, rather than a scheduled task per modifier. Pending timers are cancelled when the player quits or changes world, on `/attributioner reload`, when the plugin is disabled, and by `/attributioner remove`. The modifier is never saved to player data, so a crash part way through a timer can't leave a player modified after they rejoin.

### Automation

`timed` is built to be re-run on a short loop by another plugin or a bot, for example a booster that should hold an attribute on every player while it is active. Run the command every 2 seconds with a 5 second duration and `silent`:

```
attributioner timed @a block_break_speed:0.4:ADD_SCALAR 5 silent
```

Each run replaces the modifier and restarts its 5 second timer, so it stays on while the loop runs and drops off about 5 seconds after the loop stops or the player leaves. Players in an excluded world (such as a lobby) don't receive it. To run it per player instead, use the player's name in place of `@a`.

## Manual modifiers

```
/attributioner apply <player> <attribute> <amount> <operation>
/attributioner apply add5tar scale 1 ADD_SCALAR
/attributioner remove <player> <attribute|all>
/attributioner remove add5tar scale
```

`apply` takes the same arguments as `timed`, without `<seconds>`. The modifier uses the key `attributioner-manual:<attribute>` and stays until it is removed or the player changes world or quits. Applying the same attribute again replaces the existing manual modifier rather than stacking.

`remove` removes the player's manual and timed modifiers for the given attribute and cancels any pending timer for it. `all` does the same for every attribute. With `@a` in place of a player name it does this for every online player; `timed-all-excluded-worlds` is not applied to `remove`. Region modifiers are never touched by `remove`, since they are managed by the region tracking. Tab completion for `remove` only suggests attributes the player currently has manual or timed modifiers on.

Manual and timed modifiers have separate keys, so a manual and a timed modifier on the same attribute both apply at once. Manual modifiers are not persistent: like every `attributioner-*` modifier, they are removed when the player quits, joins or changes world and on `/attributioner reload`.

## Persistence

All modifiers are added as transient modifiers, which the server does not write to player data. Older versions used permanent modifiers, which are saved. Plugins that keep separate player data per world, such as MyWorlds with `useWorldInventories`, could save one when a player left a world and restore it when they came back, after its timer had already run out.

One tick after a player changes world, every `attributioner-*` modifier on them is removed, including any old permanent ones restored from player data, and their pending timers are cancelled. This includes moving between a world and its Nether or End. Modifiers for the regions they are now in are then applied. A booster that re-runs `timed` on a loop applies its modifiers again on its next run.

## Building

This plugin uses Gradle and targets Java 25. The build always compiles with a JDK 25 toolchain, whichever JDK runs Gradle, so a JDK 25 must be installed. The server must also run on Java 25 or newer. Run:

```bash
./gradlew build
```

The resulting JAR will be placed in `build/libs/`.

## Configuration

Example `config.yml`:

```yaml
timed-all-excluded-worlds:
  - hclobby
regions:
  low_gravity_zone:
    gravity:
      amount: -0.05
      operation: ADD_NUMBER
  fast_zone:
    movement_speed:
      amount: 0.1
      operation: MULTIPLY_SCALAR_1
```

`timed-all-excluded-worlds` lists worlds whose players are skipped by `/attributioner timed @a`. Names are matched case-insensitively. It defaults to an empty list (`[]`), and `/attributioner reload` picks up changes.

Each key under `regions` corresponds to a WorldGuard region by ID. Attribute names are looked up in Paper's attribute registry, so `gravity` and `minecraft:gravity` both work. Invalid names are logged and skipped. When a player is within that region, the listed attribute modifiers are applied. Attributes are removed when the player leaves the region or when the plugin reloads.

## Usage

1. Install WorldGuard on your Paper server.
2. Place the built Attributioner JAR in the `plugins` directory and start the server.
3. Edit the generated `config.yml` to define your regions and attribute modifiers.
4. Use `/attributioner reload` to reload the configuration without restarting the server.
5. Use `/attributioner regions` to list all configured region attributes.
6. Use `/attributioner debug` to toggle debug logging.
7. Use `/attributioner info <player>` to view custom modifiers currently applied to a player.
8. Use `/attributioner timed <player> <attribute> <amount> <operation> <seconds>` to apply a temporary modifier, e.g. from a stream bot over RCON, or `/attributioner timed @a <attribute:amount:operation>,... <seconds> silent` from an automated loop.
9. Use `/attributioner apply` and `/attributioner remove` to add or remove a modifier by hand.

Attributes added by regions use the key prefix `attributioner-<region>` timed modifiers use `attributioner-timed` and manual modifiers use `attributioner-manual`, so anything under `attributioner-` can be safely removed when needed.
