# Commands & Permissions

## Paper, Folia & Fabric (`/haikyo`)

| Command | Permission (Paper/Folia) | Default / Fabric Level | Description |
|---|---|---|---|
| `/haikyo status [player]` | `haikyo.command.status` | `op` / level 2 | Displays connected players' Haikyo status, client version, trust level (`NONE` / `ATTESTED` / `SUSPECT`), sampling flag, and signal count. |
| `/haikyo info <player>` | `haikyo.admin.info` | `op` / level 2 | Requests client build, OS/CPU/GPU/RAM/display, average FPS, salted HWID, active mods, and guard signals. Logged in `audit.log`. |
| `/haikyo hwid <player>` | `haikyo.admin.info` | `op` / level 2 | Requests the player's salted per-server SHA-256 HWID. Logged in `audit.log`. |
| `/haikyo screenshot <player>` | `haikyo.admin.screenshot` | `op` / level 2 | Requests the next rendered in-game frame (game-only, mandatory HUD notice to player) delivered privately to the requesting admin via temporary link or file. Logged in `audit.log` (no image). |
| `/haikyo voice <mute\|unmute\|forcemute> <player> [seconds] [reason]` | `haikyo.admin.voice` | `op` / level 2 | Moderates a player's Simple Voice Chat audio (cancels mic packets server-side and pushes `haikyo:voice` state to the Haikyo client). Logged in `audit.log`. |
| `/haikyo pardon <player\|uuid>` | `haikyo.command.pardon` | `op` / level 2 | Removes a player from `requires-haikyo.json` so they are no longer individually required to join with Haikyo. |
| `/haikyo flagged [player\|uuid]` | `haikyo.command.pardon` | `op` / level 2 | Lists `requires-haikyo.json` newest first (who, when in server time, source, reason), or every recorded field of one entry (server, client version, trust level, signals, anticheat check...). On Velocity: `/haikyoproxy flagged`. |
| `/haikyo suspect <player> [reason]` | `haikyo.command.suspect` | `op` / level 2 | Marks an online player as `SUSPECT` (disabling relaxed anticheat checks) and adds them to `requires-haikyo.json` if `promote-suspect-to-require` is enabled. |
| `/haikyo reload` | `haikyo.command.reload` | `op` / level 2 | Reloads `config.yml`, localization overrides, mod rules, screenshot delivery settings, and pushes refreshed rules/voice config to online Haikyo clients. |
| `/haikyo rules <player>` | `haikyo.command.rules` | `op` / level 2 | Shows the player's effective mod rules (base + world + tiers + fair_play). |
| `/haikyo lod <pregen <world> <radius> \| purge <world> \| status <world> \| cancel <world>>` | `haikyo.command.lod` | `op` / (Paper only) | Pre-generates (already generated chunks only), inspects, cancels or deletes the server LOD cache. |
| `/haikyo map marker add <id> [#color] [name]` (at your position) or `add <id> <world> <x> <y> <z> [#color] [name]` | `haikyo.command.map` | `op` / (Paper only) | Adds a persisted server map marker and pushes it to clients. |
| `/haikyo map area add <id> <x1> <z1> <x2> <z2> [world] [#color] [name]` | `haikyo.command.map` | `op` / (Paper only) | Adds a rectangular server map area. |
| `/haikyo map <marker\|area> <remove <id> \| list>` | `haikyo.command.map` | `op` / (Paper only) | Removes (any owner) or lists markers/areas. |
| `/haikyo map accept <id>` | none | everyone | Target of the chat **[Add]** button: sends the shared waypoint to your client. |
| `/haikyo replay optout` | `haikyo.replay.optout` | `true` / everyone | Toggles appearing anonymized in other players' replays (persisted). |

### Mods v2 permissions

| Permission | Default | Effect |
|---|---|---|
| `haikyo.jei.give` | `op` | Receive items from the JEI overlay when the effective rule has `jei.cheat: server`. |
| `haikyo.jei.admin.<action>` (`haikyo.jei.admin.*`) | `op` | JEI admin buttons: `time`, `weather`, `gamemode`, `heal`, `tp_spawn`, `clear_inventory` (also needs `admin_tools: true`). |
| `haikyo.map.teleport` | `op` | Teleport from the map when the rule has `map.teleport: server`. |
| `haikyo.map.drawings.moderate` | `op` | Edit or erase anyone's shared drawings. |
| `haikyo.tier.*` | `false` | Conventional prefix for `mods.tiers[].permission`; every tier permission is declared `default: false`. |

On Fabric, these nodes are resolved through LuckPerms when installed; otherwise op level 2 grants the `op`
nodes, `haikyo.replay.optout` is granted to everyone and tier nodes are never granted.

### Parent Permission (Paper/Folia)

- `haikyo.admin` (`default: op`) grants all `haikyo.command.*` and `haikyo.admin.*` permissions.
- The `/haikyo` command itself has no command-level permission, so players can use `replay optout` and `map accept`; every admin subcommand checks its own permission.

## Velocity (`/haikyoproxy`, alias `/hkp`)

| Command | Permission | Description |
|---|---|---|
| `/haikyoproxy status` | `haikyo.command.status` | Displays proxy-wide Haikyo session status across all connected players. |
| `/haikyoproxy pardon <player\|uuid>` | `haikyo.command.pardon` | Removes a player from the proxy's `requires-haikyo.json`. |
| `/haikyoproxy reload` | `haikyo.command.reload` | Reloads proxy `config.yml` and attestation keys/revocations. |
