# Configuration Reference (`config.yml`)

This file documents all configuration keys supported by `haikyo-paper` (Paper & Folia), `haikyo-velocity` (Velocity), and `haikyo-fabric` (Fabric).

**Automatic updates.** On startup and on `/haikyo reload`, keys added in a newer plugin version are inserted into your existing `config.yml` with their comments, next to their siblings. Your values, comments and order are kept; sections you removed from the owner-data tables (`attestation.public-keys`, `mods.rules`, `mods.tiers`, `mods.worlds`, `anticheat.checks`) are not brought back. The previous file is saved as `config.yml.bak` and the console lists the keys that were added.

## General

| Key | Type | Default | Description |
|---|---|---|---|
| `language` | string | `en_us` | Default language for console logs and fallback messages (`en_us`, `pt_br`, `es_es`). Players see messages in their own client locale when supported. |
| `role` | string | `auto` | `auto`, `standalone`, `backend`, or `proxy`. In `auto` mode, Paper/Folia inspects `config/paper-global.yml` for Velocity forwarding and uses `backend` if `link.shared-secret` is set, otherwise safely falls back to `standalone` with a warning. |
| `server-address` | string | `""` | Canonical public address (e.g. `play.example.com:25565`) validated against signed attestation tokens. Leave empty to accept any address. |
| `server-id` | string | `"haikyo-server"` | Identifier advertised to clients in `haikyo:control` `hello` (used by clients to scope per-server/per-network consent and default HWID salt). |
| `download-url` | string | `"https://haikyo.conquister.net"` | URL included in kick messages when Haikyo is required. |
| `require-haikyo` | boolean | `false` | When `true`, all players must complete Haikyo attestation within `attestation-timeout-seconds`. |
| `attestation-timeout-seconds` | int | `15` | Grace period before kicking a player who is required to use Haikyo (globally or via `requires-haikyo.json`). |
| `consent-scopes` | list | `[version, integrity, mods, inputs]` | Scopes requested on the client's first-join consent screen. Optional admin scopes: `environment`, `screenshot`. |

## Attestation (`attestation.*`)

| Key | Type | Default | Description |
|---|---|---|---|
| `attestation.public-keys` | map | `{}` | Map of `key_id -> Base64 Ed25519 public key` (accepts raw 32-byte keys or X.509 SPKI DER keys). Never place private keys here. |
| `attestation.revoked-versions` | list | `[]` | Client version strings explicitly rejected by this server. |
| `attestation.require-no-agent` | boolean | `true` | Marks a player `SUSPECT` if their integrity report indicates Agent Control (`--control`) is active. |
| `attestation.report-interval-min-seconds` | int | `15` | Minimum randomized interval between client integrity reports. |
| `attestation.report-interval-max-seconds` | int | `45` | Maximum randomized interval between client integrity reports. Missing reports beyond `2 * max + 10s` mark the player `SUSPECT`. |

## Proxy Link (`link.*`)

| Key | Type | Default | Description |
|---|---|---|---|
| `link.shared-secret` | string | `""` | Shared HMAC-SHA256 secret between Velocity (`proxy`) and Paper/Folia (`backend`). Must be identical on both sides. If empty or invalid on a backend, the backend rejects forged proxy claims and falls back to `standalone`. |
| `link.session-ttl-seconds` | int | `60` | Validity duration of signed `haikyo:link` transfer frames. |
| `link.sync-requires-to-proxy` | boolean | `true` | On backend (Paper/Folia): propagates `requires-haikyo.json` promotions (`/haikyo suspect` and `always`-check anticheat flags) and `/haikyo pardon` to Velocity over signed `haikyo:link` (`0x03`). Set `false` to keep `requires-haikyo.json` strictly local to the backend. |
| `link.accept-backend-requires-sync` | boolean | `true` | On Velocity (`proxy`): controls whether the proxy accepts signed `haikyo:link` (`0x03`) require/pardon sync frames from backend servers. |

## Mod Rules (`mods.*`)

```yaml
mods:
  rules:
    zoom:
      action: limit          # allow | limit | block
      params:
        max_factor: 2.0      # arbitrary mod-declared parameters
      reason: "PvP zoom cap"
    minimap:
      action: block
      reason: "Disabled on this server"
  waypoints:
    enabled: true
    markers:
      - id: spawn
        name: Spawn
        world: minecraft:overworld
        x: 0.0
        y: 64.0
        z: 0.0
        color: "#FF6B35"
```

Clients apply `mods.rules` locally and report active mod states in signed integrity reports. Any mismatch emits a `ModSignalEvent` and transitions the player to `SUSPECT`.

### Per-player effective rules (mods v2)

`mods.rules` is the base. Each player receives **effective** rules computed in this order:

1. `mods.rules` (base);
2. `mods.worlds.<world>` — per-world override (Bukkit world name such as `world_pvp`, or a dimension key such as `minecraft:the_nether`);
3. `mods.tiers[]` — permission tiers in order; every matching tier is applied and the **last match wins field by field** (only the fields/params it lists);
4. `map.fair_play: true` expands to `cave_mode`, `radar_players`, `radar_mobs` and `nether_roof` = `false`.

An override that changes `action` without a `reason` clears the old reason; a final `block` carries no params.
Rules are re-sent (only when they actually change) on join, LuckPerms permission recalculation, world change,
`/haikyo reload`, and every 15 s as a fallback for permission plugins without events. `/haikyo rules <player>`
shows a player's effective rules. Integrity reports are audited against each player's effective rules, with the
param semantics of the v2 mods (ranked enums such as `jei.cheat` off < creative < server, `0 = unlimited` caps,
and "must stay on" flags such as `replay.notify`); mismatches raise `mod_rule_violation:<mod>[:<param>]` and `SUSPECT`.

Tier permissions are declared with `default: false`, so operators do not get them implicitly.

```yaml
mods:
  rules:
    jei:    { action: allow, params: { cheat: creative } }
    map:    { action: allow, params: { cave_mode: true } }
    replay: { action: allow, params: { voice: all, notify: true } }
    lod:    { action: allow, params: { server: false, max_distance: 256 } }
  tiers:
    - permission: haikyo.tier.vip
      rules:
        lod: { params: { server: true, server_radius: 256, server_rate_kbps: 2048 } }
    - permission: haikyo.admin
      rules:
        jei: { params: { cheat: server, admin_tools: true } }
        map: { params: { teleport: server } }
  worlds:            # applied before the tiers
    world_pvp:
      map: { params: { fair_play: true } }
      replay: { action: block, reason: "No recording in the arena" }
```

### JEI endpoint (`mods.jei`, `haikyo:mod/jei`, `jei@1`)

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Offer the endpoint (behaviour is still gated by the `jei` rule). |
| `max_give_cap` | `2304` | Hard cap per `give`, whatever the rule's `max_give` says. |
| `max_enchant_level` | `10` | Highest enchantment level accepted in a `give`. |
| `admin_actions` | `[time, weather, gamemode, heal, tp_spawn, clear_inventory]` | Admin tab buttons; each needs `haikyo.jei.admin.<action>` and `admin_tools: true`. |
| `info` | `[]` | `{item, lines}` "server info" pages. |
| `recipes` | `[]` | Custom recipes (same JSON as the `recipes` message). |
| `messages_per_second` | `8` | Per-player rate limit. |

`give` requires `jei.cheat: server` and `haikyo.jei.give`. The item id must be `namespace:path`; only the
`custom_name`/`item_name`, `lore`, `enchantments`, `unbreakable` and `damage` components are applied (others are ignored and logged).

### Map endpoint (`mods.map`, `haikyo:mod/map`, `map@1`)

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Offer the endpoint (`waypoints@1` keeps working independently). |
| `markers` / `areas` | `[]` | Server markers `{id, name, world, x, y, z, color, icon?, folder?}` and areas `{id, name, world, color, fill, points: [[x, z], ...]}`. |
| `teleport.cooldown_seconds` | `30` | Cooldown between map teleports (needs `map.teleport: server` + `haikyo.map.teleport`). |
| `teleport.cost_levels` | `0` | XP levels charged per teleport (creative is free). |
| `drawings.max_per_player` / `max_per_world` / `max_bytes` | `64` / `256` / `4096` | Shared drawing limits (`share_drawings: true`). Only the author or `haikyo.map.drawings.moderate` may edit/erase. Stored in `map/drawings/<world>.json`. |
| `pings.scope` / `pings.range` | `team` / `0` | `team` (scoreboard team), `world` or `off`; range in blocks (0 = unlimited). |
| `share.enabled` / `share.range` | `true` / `0` | Chat share with a clickable **[Add]** button (`/haikyo map accept <id>`, valid 10 min). |
| `messages_per_second` | `10` | Per-player rate limit. |

Markers/areas added with `/haikyo map` are persisted in `map/markers.json` / `map/areas.json`.

### Replay endpoint (`mods.replay`, `haikyo:mod/replay`, `replay@1`)

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Offer the endpoint. |
| `notify_scope` / `notify_radius` | `nearby` / `64` | Who is told when someone with `notify: true` starts/stops recording (`nearby` or `all`). |
| `log` | `true` | Log recording start/stop. |
| `markers` | `{kills: true, deaths: true, advancements: false}` | Timeline markers sent to the involved recording players. |

A recording that is blocked (rule, `record: false`, `worlds` list) or longer than `max_minutes` is stopped with
`stop`. `/haikyo replay optout` is persisted in `replay-optout.json` and broadcast to recorders as `opt_out`.

### Server-side LOD (`mods.lod`, `haikyo:mod/lod`, `lod@1`, Paper/Folia only)

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Offer the endpoint; only players whose effective `lod` rule has `server: true` are served. |
| `pregenerate` / `pregenerate_radius` | `false` / `512` | Voxelize already generated chunks around spawn at startup (radius in chunks). |
| `threads` | `2` | Voxelizer threads (restart to change). |
| `levels` | `5` | Detail levels offered (level 0 = 32^3 blocks per section). |
| `memory_cache_mb` | `64` | In-memory LRU in front of the disk cache `plugins/Haikyo/lod/<world>/`. |
| `max_chunk_loads` | `8` | Chunk loads in flight (`getChunkAtAsync(x, z, false)`: never generates terrain). |
| `max_queue_per_player` / `max_inflight_per_player` / `max_pending` | `4096` / `8` / `4096` | Back-pressure; overflow replies `busy {retry_ms}`. |
| `busy_retry_ms` | `2000` | `retry_ms` sent with `busy`. |
| `invalidate_seconds` | `5` | Block changes are re-voxelized and announced with `have` at this interval. |

Bandwidth is a per-player token bucket of `server_rate_kbps` (rule param); `want` entries farther than
`server_radius` chunks are dropped. Blocks use the exact `0xB1` format of the client spec (FNV-1a 64 hash, zlib),
verified bit-exact against the Rust client test vector.

## Integrated Anticheat (`anticheat.*`)

| Key | Type | Default | Description |
|---|---|---|---|
| `anticheat.sampling-fraction` | double | `0.05` | Fraction of `ATTESTED` players (0.0–1.0) randomly selected to run ALL checks unrelaxed for ongoing false-positive measurement and integrity auditing. |
| `anticheat.promote-suspect-to-require` | boolean | `true` | Automatically adds players flagged by `always` checks or `/haikyo suspect` to `requires-haikyo.json`. |
| `anticheat.always-check-suspect` | boolean | `true` | A flag in an `always` check marks the player `SUSPECT` (and adds them to `requires-haikyo.json` with `promote-suspect-to-require`). Set `false` so the anticheat only punishes on its own and only `/haikyo suspect` marks players; relaxed checks stay relaxed for attested Haikyo players. |
| `anticheat.block-suspect` | boolean | `false` | Kicks a player the moment they become `SUSPECT` (`/haikyo suspect`, a client signal, an `always` check flag, a missing integrity report) and keeps them out until `/haikyo pardon`. Blocked players are kept in `requires-haikyo.json` and synced to the proxy. Enable it on the Velocity proxy too, where client signals and missing reports are judged. Resource packs never make a player suspect. |
| `anticheat.use-input-telemetry` | boolean | `true` | Verifies signed `haikyo:ac` per-tick gameplay inputs (movement/look/attack/use only — never chat/text keys) to corroborate relaxed flags. |
| `anticheat.checks.<ac>.<check>` | `always` \| `relaxed` | `always` | Classifies checks per anticheat (`grim`, `vulcan`, `generic`). Supports trailing `*` wildcards (e.g. `aim*`). Unlisted checks ALWAYS default to `always`. |
| `anticheat.generic-adapter.enabled` | boolean | `false` | Enables command-based flag filtering for other anticheats. |
| `anticheat.generic-adapter.command-patterns` | list | `[]` | Command prefixes to filter (`"<prefix>"` or `"<prefix>|<checkName>"`). |

### Default Anticheat Check Table

| Anticheat | `always` (NEVER relaxed) | `relaxed` (cancelled for non-sampled `ATTESTED`) |
|---|---|---|
| **GrimAC** | `reach`, `timer`, `badpackets*`, `fly*`, `speed*`, all unlisted checks | `simulation`, `aim*`, `post*`, `groundspoof` |
| **Vulcan** | `reach*`, `flight*`, `speed*`, `timer*`, `badpackets*`, all unlisted checks | `aim*`, `strafe*`, `groundspoof*` |
| **Generic** | `reach*`, `fly*`, `speed*`, all unlisted checks | `aim*`, `simulation*` |

- **GrimAC**: Automatically hooked when GrimAC is installed (soft-depend). Cancels `FlagEvent` only for `relaxed` checks on non-sampled `ATTESTED` players.
- **Vulcan**: Hooked via runtime reflection on `me.frep.vulcan.api.event.VulcanFlagEvent` (no proprietary JAR bundled). Ensure `settings.enable-api: true` is set in Vulcan's config.
- **Generic**: Filters configured commands via `anticheat.generic-adapter` and accepts external suspect reports via `/haikyo suspect <player> [reason]`.

## Admin Tools (`admin.*`)

| Key | Type | Default | Description |
|---|---|---|---|
| `admin.hwid-salt` | string | `""` | Per-server salt mixed into the client's SHA-256 HWID derivation (`defaults to server-id` when empty). Two servers always see different HWIDs for the same PC. |
| `admin.audit-retention-days` | int | `30` | Days before entries in `audit.log` are automatically pruned. `audit.log` stores who/whom/when only — NEVER screenshot images. |
| `admin.screenshot.delivery` | string | `builtin` | `builtin`, `upload`, or `file`. |
| `admin.screenshot.ttl-seconds` | int | `3600` | Link & file expiry (default 1 hour). Expired tokens return HTTP `404` and delete the file from disk. |
| `admin.screenshot.max-width` / `max-height` | int | `1280` / `720` | Maximum downscaled dimensions requested from the client. |
| `admin.screenshot.jpeg-quality` | int | `75` | JPEG compression quality (`20..95`). |
| `admin.screenshot.max-bytes` | int | `1048576` | Maximum JPEG size (`<= 1 MiB`). |
| `admin.screenshot.builtin.bind-host` / `port` | string / int | `"0.0.0.0"` / `8765` | Embedded HTTP server bind address for serving `/haikyo/s/<128-bit-token>`. |
| `admin.screenshot.builtin.public-url` | string | `""` | Public base URL (e.g. `https://screens.example.com:8765`). If empty, automatically falls back safely to `file` mode (`plugins/Haikyo/screens/`). |
| `admin.screenshot.upload.url` / `auth-header` | string | `""` | Owner-controlled HTTP `PUT` endpoint (supports `{token}` placeholder) and optional `Authorization` header. |

## Voice Chat (`voice.*`, Mode A — Simple Voice Chat)

| Key | Type | Default | Description |
|---|---|---|---|
| `voice.mode` | string | `auto` | `auto` (enables Mode A if Simple Voice Chat is installed), `svc`, or `off`. |
| `voice.max-distance` | double | `48.0` | Server-enforced normal voice range in blocks. |
| `voice.whisper-distance` | double | `16.0` | Server-enforced whisper voice range in blocks. |
| `voice.falloff-mode` | string | `natural` | Attenuation curve sent to Haikyo clients (`natural`, `linear`, `inverse`, `exponential`). |
| `voice.falloff-factor` | double | `1.0` | Attenuation multiplier. |
| `voice.allow-groups` | boolean | `true` | Whether players may join SVC groups (enforced via `JoinGroupEvent`). |
| `voice.recording-allowed` | boolean | `false` | Recording is disabled by default; this plugin never records audio. |

## Dynamic Permissions (`permissions.*`) & LuckPerms Contexts

| Key | Type | Default | Description |
|---|---|---|---|
| `permissions.on-haikyo` | list | `[]` | Permission nodes granted dynamically on Paper/Folia while the player is connected with Haikyo Client (works even without LuckPerms). |
| `permissions.on-attested` | list | `[]` | Permission nodes granted while the player's trust level is `ATTESTED` (immediately revoked if trust drops to `SUSPECT`/`NONE` or on quit). |

When **LuckPerms** is installed on Paper, Folia, Velocity, or Fabric, Haikyo also registers dynamic contexts (`haikyo-client`, `haikyo-attested`, `haikyo-trust`, `haikyo-channel`). See [docs/api.md](api.md) for usage examples.
