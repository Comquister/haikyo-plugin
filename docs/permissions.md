# Commands & Permissions

## Paper, Folia & Fabric (`/haikyo`)

| Command | Permission (Paper/Folia) | Default / Fabric Level | Description |
|---|---|---|---|
| `/haikyo status [player]` | `haikyo.command.status` | `op` / level 2 | Who uses Haikyo, client version, and what each player allowed or declined. With a player: also the available queries and the modules blocked at runtime. |
| `/haikyo info <player>` | `haikyo.admin.info` | `op` / level 2 | Asks the client for game info (version, modules, packs, shader) and PC parts. Scopes `game` and `environment`. |
| `/haikyo dlls <player>` | `haikyo.admin.dlls` | `op` / level 2 | Asks for the libraries loaded in the game. Chat shows a summary; the full list is saved in `libraries/` in the plugin folder. Scope `libraries`, Windows only. |
| `/haikyo hwid <player>` | `haikyo.admin.hwid` | `op` / level 2 | Asks for the hardware id made for this server. Scope `environment`. It is not a person: PCs with the same parts share it. |
| `/haikyo screenshot <player>` | `haikyo.admin.screenshot` | `op` / level 2 | Asks for one frame of the game. The player sees a notice. The image goes only to whoever asked, as a link or file. Scope `screenshot`. |
| `/haikyo voice <mute\|unmute\|forcemute> <player> [seconds] [reason]` | `haikyo.admin.voice` | `op` / level 2 | Moderates a player's Simple Voice Chat audio (cancels mic packets server-side and pushes `haikyo:voice` state to the Haikyo client). Logged in `audit.log`. |
| `/haikyo reload` | `haikyo.command.reload` | `op` / level 2 | Reloads `config.yml`, localization overrides, mod rules, screenshot delivery settings, and pushes refreshed rules/voice config to online Haikyo clients. |
| `/haikyo rules <player>` | `haikyo.command.rules` | `op` / level 2 | Shows the player's effective mod rules (base + world + tiers + fair_play). |
| `/haikyo lod <pregen <world> <radius> \| purge <world> \| status <world> \| cancel <world>>` | `haikyo.command.lod` | `op` / (Paper only) | Pre-generates (already generated chunks only), inspects, cancels or deletes the server LOD cache. |
| `/haikyo map marker add <id> [#color] [name]` (at your position) or `add <id> <world> <x> <y> <z> [#color] [name]` | `haikyo.command.map` | `op` / (Paper only) | Adds a persisted server map marker and pushes it to clients. |
| `/haikyo map area add <id> <x1> <z1> <x2> <z2> [world] [#color] [name]` | `haikyo.command.map` | `op` / (Paper only) | Adds a rectangular server map area. |
| `/haikyo map <marker\|area> <remove <id> \| list>` | `haikyo.command.map` | `op` / (Paper only) | Removes (any owner) or lists markers/areas. |
| `/haikyo map accept <id>` | none | everyone | Target of the chat **[Add]** button: sends the shared waypoint to your client. |
| `/haikyo replay optout` | `haikyo.replay.optout` | `true` / everyone | Toggles appearing anonymized in other players' replays (persisted). |

Every query is written to `audit.log` with who asked, including queries made by other plugins. The answer is not.

### Mods v2 permissions

| Permission | Default | Effect |
|---|---|---|
| `haikyo.jei.give` | `op` | Receive items from the JEI overlay when the effective rule has `jei.cheat: server`. |
| `haikyo.jei.admin.<action>` (`haikyo.jei.admin.*`) | `op` | JEI admin buttons: `time`, `weather`, `gamemode`, `heal`, `tp_spawn`, `clear_inventory` (also needs `admin_tools: true`). |
| `haikyo.map.teleport` | `op` | Teleport from the map when the rule has `map.teleport: server`. |
| `haikyo.map.drawings.moderate` | `op` | Edit or erase anyone's shared drawings. |
| `haikyo.screen.admin` | `op` | World screens: place anywhere and edit/remove/control any screen (`mods.screen`). |
| `haikyo.screen.place` | `op` | World screens: place where `mods.screen.place` allows (`vip_claim` inside own claim, `vip_world` anywhere). |
| `haikyo.screen.public.admin` | `op` | Public screens: create, configure (`home`, `domains`, zoom, address) and remove them, and take control of any of them at any time. |
| `haikyo.screen.public.use` | `true` | Public screens: take control of one within `mods.screen.public.reach` blocks. Granted to everyone when `mods.screen.public.use_default` is `true` (the default); with `false`, only players who have this node. |
| `haikyo.tier.*` | `false` | Conventional prefix for `mods.tiers[].permission`; every tier permission is declared `default: false`. |

On Fabric, these nodes are resolved through LuckPerms when installed; otherwise op level 2 grants the `op`
nodes, `haikyo.replay.optout` is granted to everyone and tier nodes are never granted.

### Parent Permission (Paper/Folia)

- `haikyo.admin` (`default: op`) grants all `haikyo.command.*` and `haikyo.admin.*` permissions.
- The `/haikyo` command itself has no command-level permission, so players can use `replay optout` and `map accept`; every admin subcommand checks its own permission.

## Velocity (`/haikyoproxy`, alias `/hkp`)

| Command | Permission | Description |
|---|---|---|
| `/haikyoproxy status` | `haikyo.command.status` | Haikyo status of the players on the proxy. |
| `/haikyoproxy reload` | `haikyo.command.reload` | Reloads the proxy's `config.yml`. |

Queries run on the servers behind the proxy, not on the proxy.

## PumpkinMC (`/haikyo`)

| Command | Permission | Description |
|---|---|---|
| `/haikyo status [player]` | `haikyo-pumpkin:haikyo.command.status` | Who uses Haikyo, client version, what each player allowed or declined, and the available queries. |
| `/haikyo info <player>` | `haikyo-pumpkin:haikyo.admin.info` | Asks for game info and PC parts. Scopes `game` and `environment`; if the player allowed only one, you get that half. |
| `/haikyo dlls <player>` | `haikyo-pumpkin:haikyo.admin.dlls` | Asks for the libraries loaded in the game. The console shows all of them; chat shows a summary and the ones outside the system and game folders or without a valid signature. Scope `libraries`, Windows only. |
| `/haikyo hwid <player>` | `haikyo-pumpkin:haikyo.admin.hwid` | Asks for the hardware id made for this server. Scope `environment`. |
| `/haikyo screenshot <player>` | `haikyo-pumpkin:haikyo.admin.screenshot` | Asks for one frame of the game. Saved only as a file on the server. Scope `screenshot`. |

- Every `/haikyo` command also needs `haikyo-pumpkin:haikyo.admin`. All these permissions default to op level 2.
- A player who is given `haikyo-pumpkin:haikyo.admin` gets every command. To take one away, set its own permission to `false`. Giving only a command's permission, without `haikyo.admin`, is not enough.
- LuckPerms does not exist on Pumpkin. Use op levels, or another Pumpkin plugin that sets permissions.
- `info` and `hwid` use the same query, and the client answers it once every 5 seconds. `/haikyo hwid` right after `/haikyo info` asks you to try again in a few seconds.
- Queries sent to the client are written to `audit.log`. The answer is not.

## Changed in 0.7

- `/haikyo suspect`, `/haikyo pardon` and `/haikyo flagged` are gone, and so are `haikyo.command.suspect` and `haikyo.command.pardon`.
- `/haikyo hwid` has its own permission, `haikyo.admin.hwid`. Staff who only have `haikyo.admin.info` need it to keep using the command.
- `/haikyo info` no longer shows the hardware id.
- The LuckPerms contexts `haikyo-attested` and `haikyo-trust` are gone. `haikyo-channel` appears once the player allows `version` or `game`.
