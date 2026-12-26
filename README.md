# Haikyo Plugin

[![License: AGPL v3+](https://img.shields.io/badge/License-AGPLv3%2B-blue.svg)](LICENSE)

Official server-side plugin and mod suite for integrating Minecraft servers (**Paper**, **Folia**, **Velocity**, **Fabric**, and **PumpkinMC**) with the **Haikyo Client**.

- **Open protocol (`haikyo:*`)**: any server can implement it, with or without this plugin. The specification is in [docs/protocol.md](docs/protocol.md). Players without Haikyo play normally unless `require-haikyo` is on.
- **Module rules (`mods.rules`)**: `allow`, `limit` (with parameters such as `zoom.max_factor`) or `block` any Haikyo module while the player is on the server. Other plugins can block a module for one player at runtime.
- **Client queries (`haikyo:admin`)**: game info, PC parts, libraries loaded in the game, and a screenshot of the game. The player accepts or declines the list and can revoke it later. Every query goes to `audit.log`.
- **The client informs, the server decides**: a modified client can lie, so the answers are hints, not proof. The plugin does not judge or punish players.
- **Native Paper, Folia & Fabric support**:
  - Single Paper/Folia JAR (`folia-supported: true`) using only Folia entity/region/async schedulers and thread-safe state.
  - Native **Fabric 26.3** server mod (`haikyo-fabric`) sharing the same `haikyo-core`.
  - **Velocity 4.x** proxy plugin (`haikyo-velocity`) with its own handshake at the door, letting the servers behind it do theirs.
- **Simple Voice Chat Mode A (`haikyo:voice`)**: soft-depend integration with Simple Voice Chat applying server distance/falloff overrides and mute/force-mute moderation while keeping native SVC UDP transport and zero audio recording by default.
- **Mods v2 (per-player rules + server endpoints)**: effective rules per player (`mods.rules` + per-world overrides + LuckPerms/permission tiers + `fair_play`), re-sent on permission/world change; server endpoints for **JEI** (`jei@1`: validated give, admin tab, server info pages & recipes), **Map** (`map@1`: server markers/areas, shared drawings with moderation, validated teleport, chat share, team pings), **Replay** (`replay@1`: notifications, server stop, timeline markers, persisted opt-out) and **server-side LOD** (`lod@1`, Paper/Folia: async voxelizer, disk cache, invalidation, per-player rate limit). See [docs/configuration.md](docs/configuration.md).
- **Public Java API (`haikyo-api`)**: lets other plugins and server mods query a client, block a module for one player, read consent, register `haikyo:mod/<id>` channels, and publish JEI info/recipes, map markers/areas and replay markers (`HaikyoModsApi`).
- **3 Languages out of the box**: English (`en_us`), Brazilian Portuguese (`pt_br`), and Spanish (`es_es`).

---

## Resumo em Português (PT-BR)

Plugin e mod oficial do servidor para integração com o **Haikyo Client** em **Paper**, **Folia**, **Velocity**, **Fabric** e **PumpkinMC**:

- **Protocolo aberto**: qualquer servidor pode implementar, com ou sem este plugin ([docs/protocol.md](docs/protocol.md)). Quem não usa o Haikyo joga normalmente, exceto com `require-haikyo: true`.
- **Regras de módulos (`mods.rules`)**: `allow`, `limit` (com parâmetros de cada módulo) e `block`, enquanto o jogador está no servidor. Outros plugins podem desligar um módulo para um jogador só.
- **Consultas ao cliente (`haikyo:admin`)**: `/haikyo info`, `/haikyo dlls`, `/haikyo hwid` e `/haikyo screenshot`. O jogador aceita ou recusa a lista e pode revogar depois. Todo print mostra um aviso na tela, e toda consulta vai para o `audit.log`.
- **O cliente informa, o servidor decide**: um cliente modificado pode mentir, então as respostas são pistas, não provas. O plugin não julga nem pune ninguém.
- **Voice chat integrado (Modo A)**: integração opcional ao **Simple Voice Chat** com alcance/queda definidos pelo servidor e moderação (`mute`/`forcemute`), sem gravação de áudio por padrão.
- **Paper + Folia no mesmo JAR** (sem `Bukkit.getScheduler()`), **Velocity** e **Fabric 26.3** compartilhando o mesmo `haikyo-core`.
- **Mods v2**: regras efetivas por jogador (base + mundo + tiers de permissão + `fair_play`), reenviadas ao mudar permissão/mundo; endpoints de servidor para **JEI** (dar item validado, aba Admin, info e receitas do servidor), **Mapa** (marcadores/áreas, desenhos compartilhados com moderação, teleporte validado, compartilhar no chat com botão [Adicionar], pings de time), **Replay** (avisos, parada pelo servidor, marcadores, opt-out) e **LOD no servidor** (Paper/Folia).
- **Licença AGPL-3.0-or-later** (copyleft forte também para código em rede).

---

## Modules

| Module | Platform | Description |
|---|---|---|
| `haikyo-api` | All (Java) | Public Java API for third-party plugins & server mods (`HaikyoApi`, queries, `PlayerSession`, `HaikyoModsApi`). |
| `haikyo-core` | All (Java) | Pure-Java core (wire framing & fragmentation, `HaikyoSessions`, `ClientQueries`, `mods.rules`, config migration, `AuditLogger`, `ScreenshotDeliveryService`, `VoiceModerationManager`, localization). Zero platform imports. |
| `haikyo-paper` | Spigot, Paper, Purpur & Folia 1.8 – 26.3 | Self-contained Java 8+ multi-version plugin JAR (`api-version: '1.13'`, `folia-supported: true`), automatic Folia/Paper regionized scheduler detection with legacy Bukkit fallback, Adventure & legacy text/kick/locale compatibility, full `/haikyo` commands, Simple Voice Chat Mode A adapter, and `waypoints` sync. |
| `haikyo-velocity` | Velocity 4.3.1+ | Self-contained Velocity proxy plugin JAR implementing the `proxy` role. |
| `haikyo-fabric` | Fabric 26.3 | Self-contained Fabric server mod JAR reusing `haikyo-core`, Brigadier `/haikyo` commands, `waypoints`, `haikyo:admin`, and Simple Voice Chat Mode A entrypoint. |
| `haikyo-pumpkin-wasm` | PumpkinMC (Wasm Component) | Universal WebAssembly Component plugin (`haikyo-pumpkin.wasm`) targeting `pumpkin-plugin-api` (`wasm32-wasip2`). Runs sandboxed across Linux, Windows, and macOS with module rules and client queries. |

## Platform Feature Matrix

Comparison of features across server implementations:

| Feature / Subsystem | Paper & Folia (`haikyo-paper`) | Fabric (`haikyo-fabric`) | Velocity (`haikyo-velocity`) | PumpkinMC (`haikyo-pumpkin-wasm`) |
|---|:---:|:---:|:---:|:---:|
| **Language & Runtime** | Java 8 – 25 (MC 1.8 – 26.3) | Java 25 | Java 25 | Rust (WebAssembly / WASI P2) |
| **Folia Compatibility** | ✅ Full (`folia-supported: true`) | N/A | N/A | N/A (Pumpkin Wasm runtime) |
| **Wire Framing & Defrag** | ✅ Yes (64 frags, SHA-256) | ✅ Yes | ✅ Yes | ✅ Yes |
| **Module rules (`mods.rules`)** | ✅ Yes | ✅ Yes | N/A (backend owns rules) | ✅ Yes |
| **Module block per player (API)** | ✅ Yes | ✅ Yes | N/A | ❌ No |
| **Client queries** | ✅ `info`, `dlls`, `hwid`, `screenshot` | ✅ `info`, `dlls`, `hwid`, `screenshot` | N/A (backend asks) | ✅ `info`, `dlls`, `hwid`, `screenshot` |
| **`require-haikyo` / `require-consent`** | ✅ Yes | ✅ Yes | ✅ Yes | ✅ Yes |
| **Screenshot delivery** | ✅ File, embedded HTTP or upload | ✅ File, embedded HTTP or upload | N/A | ⚠️ File only |
| **Voice Chat (`haikyo:voice`)** | ✅ Simple Voice Chat Mode A | ✅ Simple Voice Chat Mode A | N/A | ❌ Planned |
| **LuckPerms Contexts** | ✅ Yes (`haikyo-client`, `haikyo-channel`) | ✅ Yes | ✅ Yes | ❌ Not available on Pumpkin |
| **Official Waypoints Mod** | ✅ Yes (`haikyo:mod/waypoints`) | ✅ Yes | N/A | ❌ Planned |
| **Per-player mod rules (tiers/worlds)** | ✅ Yes (LuckPerms event + world change) | ✅ Yes (LuckPerms or op level) | N/A (backend owns rules) | ❌ Planned |
| **JEI / Map / Replay endpoints** | ✅ Yes | ✅ Yes (via validated vanilla commands) | N/A (forwarded) | ❌ Planned |
| **Server-side LOD (`lod@1`)** | ✅ Yes | ❌ Not offered (clients use local LOD) | N/A (forwarded) | ❌ Planned |


## Requirements

- **Paper / Spigot / Purpur / CraftBukkit / Folia (`haikyo-paper`)**: Minecraft **1.8 – 26.3**, **Java 8+**
- **Velocity (`haikyo-velocity`)**: **Velocity 4.3.1+**, **Java 21/25**
- **Fabric (`haikyo-fabric`)**: **Fabric 26.3** (with Fabric API), **Java 25**
- **PumpkinMC (`haikyo-pumpkin-wasm`)**: **PumpkinMC** (Minecraft **26.3**), single universal `haikyo-pumpkin.wasm` binary (Linux, Windows, macOS)

## Quick Start

1. Build all Java JARs (or download from Releases):
   ```bash
   ./gradlew build
   ```
   Output JARs:
   - Paper / Folia: `haikyo-paper/build/libs/haikyo-paper-<version>.jar`
   - Velocity: `haikyo-velocity/build/libs/haikyo-velocity-<version>.jar`
   - Fabric: `haikyo-fabric/build/libs/haikyo-fabric-<version>.jar`
   - Public API: `haikyo-api/build/libs/haikyo-api-<version>.jar`

   For **PumpkinMC**, download `haikyo-pumpkin.wasm` from Releases (or build with `cargo build --target wasm32-wasip2 --release` inside `haikyo-pumpkin-wasm/`) and place it in `plugins/haikyo-pumpkin.wasm`. The plugin needs the `fs.write.data` permission, and its settings are in `plugins/data/haikyo-pumpkin/config.toml`: see [PumpkinMC](docs/configuration.md#pumpkinmc-configtoml).
2. Place the matching JAR in `plugins/` (Paper/Folia/Velocity) or `mods/` (Fabric) and start the server to generate `config.yml` (`config.toml` on PumpkinMC).
3. Set `server-id`, and choose in `consent-scopes` (`server_id` and `consent_scopes` on PumpkinMC) what you want to ask players for. Behind Velocity, install the plugin on the proxy and on the servers, with the same version.
4. Run `/haikyo reload` (or `/haikyoproxy reload` on Velocity). On PumpkinMC, restart the server.

## Documentation

- [Protocol specification](docs/protocol.md)
- [Configuration Reference](docs/configuration.md)
- [Commands & Permissions](docs/permissions.md)
- [Public API, LuckPerms Contexts & Dynamic Permissions](docs/api.md)
- [Privacy & LGPD/GDPR Notice for Server Owners](docs/privacy.md)

## Public API Example (`haikyo-api`)

```java
HaikyoApiProvider.get().ifPresent(api -> {
    api.registerModEndpoint("waypoints", "1", (playerId, modId, payload) -> {
        // Handle opaque bytes sent by the client on haikyo:mod/waypoints
        api.sendToPlayer(playerId, "waypoints", "{\"op\":\"clear\"}".getBytes(StandardCharsets.UTF_8));
    });

    // Turn a module off for one player, until they leave
    api.blockModule(playerId, "zoom", "Off during the match");

    // Ask the client, with the player's consent
    api.queryGame(playerId, "MyPlugin").thenAccept(result ->
        result.data().ifPresent(game -> getLogger().info(game.minecraft())));
});
```

## License

This project is licensed under the **GNU Affero General Public License v3.0 or later (AGPL-3.0-or-later)** — see [LICENSE](LICENSE) for the full text.
