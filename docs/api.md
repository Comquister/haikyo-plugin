# Haikyo Public API, LuckPerms Contexts & Dynamic Permissions

How to give permissions to Haikyo players, with or without LuckPerms, and how other plugins use `haikyo-api`.

---

## 1. LuckPerms contexts (Paper, Folia, Velocity, Fabric)

With **LuckPerms** installed, Haikyo registers two contexts per player:

| Context | Values | Meaning |
|---|---|---|
| `haikyo-client` | `true` \| `false` | Whether the player's client answered the Haikyo handshake. |
| `haikyo-channel` | for example `release`, `stable`, `beta`, `dev` | Release channel of the client. Only present after the player allows `version` or `game`. |

Both are what the client said. Do not hang anything sensitive on them.

```text
# A queue priority for Haikyo players
/lp group default permission set queue.priority.haikyo true haikyo-client=true

# Beta testers into a test world
/lp group default permission set server.beta.access true haikyo-channel=beta
```

---

## 2. Permissions without LuckPerms (Paper, Folia)

```yaml
permissions:
  on-haikyo:
    - "myserver.haikyo.badge"
```

The player gets these nodes when the handshake completes and loses them on quit.

---

## 3. Java API (`haikyo-api`)

Add `haikyo-api` as a `compileOnly` dependency and declare `softdepend: [Haikyo]` (or `depend: [Haikyo]`) in your
`plugin.yml`.

### Getting `HaikyoApi`

```java
import dev.haikyo.api.HaikyoApi;
import dev.haikyo.api.HaikyoApiProvider;
import org.bukkit.Bukkit;

// Bukkit / Paper ServicesManager
HaikyoApi api = Bukkit.getServicesManager().load(HaikyoApi.class);

// Any platform (Paper, Folia, Velocity, Fabric)
HaikyoApiProvider.get().ifPresent(haikyo -> {
    if (haikyo.isHaikyoClient(player.getUniqueId())) {
        // The client answered the handshake
    }
});
```

### Turning a module off for one player

```java
api.blockModule(playerId, "zoom", "Off during the match");
api.unblockModule(playerId, "zoom");
Set<String> blocked = api.blockedModules(playerId);
```

- The block goes on top of the rules of `config.yml`. After `unblockModule` those rules apply again.
- It lives in memory. It ends when the player leaves or the server stops, and the client saves nothing.
- The id works with or without the `haikyo.` or `extra.` prefix. The player sees the reason in the client menu.
- `blockModule` returns `false` when the player is offline, the id is invalid, or the plugin runs on a proxy. It
  works before the handshake too: the rule goes out as soon as the client answers.

### Asking the client

```java
api.queryGame(playerId, "MyPlugin").thenAccept(result -> {
    if (result.isOk()) {
        GameInfo game = result.data().get();
        getLogger().info(game.minecraft() + ", " + game.fps() + " fps");
    } else {
        getLogger().info(result.status() + " " + result.detail());
    }
});

api.takeScreenshot(playerId, staffName).thenAccept(result ->
        result.data().ifPresent(shot -> save(shot.image())));
```

| Method | Scope | Data |
|---|---|---|
| `queryGame` | `game` | `GameInfo`: version, channel, Minecraft version, language, FPS, modules, options, key binds, resource packs, shader |
| `querySystem` | `environment` | `SystemInfo`: system, CPU, RAM, GPU, storage, display, `hwid` |
| `queryLibraries` | `libraries` | `LibrariesInfo`: up to 1024 `LibraryInfo` (name, version, SHA-256, signature, signer, location) |
| `takeScreenshot` | `screenshot` | `Screenshot`: width, height, JPEG bytes |

- Every method takes `(UUID playerId, String requestedBy)` and returns `CompletableFuture<QueryResult<…>>`.
  `requestedBy` goes to `audit.log`: use the staff member's name or your plugin's name.
- The future always completes normally, within about 30 seconds. It may complete on another thread, so go back to
  your scheduler before touching the game.
- The player has to allow each scope, and it must be in `consent-scopes`. Nothing in this API skips that.

| `QueryStatus` | Meaning |
|---|---|
| `OK` | `data()` is present |
| `CONSENT_DECLINED` | The player declined |
| `CONSENT_PENDING` | The player has not answered yet, or the server does not ask for the scope |
| `RATE_LIMITED` | The client answers each kind every 5 s, and screenshots every 10 s |
| `UNSUPPORTED` | This client, its system or this server role cannot do it. Clients up to v0.1.48 only take screenshots, libraries only exist on Windows, and a proxy never asks |
| `DISABLED` | Turned off in `config.yml` |
| `FAILED` | The client could not answer, or sent something invalid |
| `TIMED_OUT` | No answer in 30 s |
| `NOT_CONNECTED` | Offline, left before answering, or not a Haikyo player |

**The client only informs.** A modified client can lie, so do not punish anyone on an answer alone. `hwid` is not a
person: PCs with the same parts share it. Resource packs in `GameInfo` are information, never a reason for suspicion.

### Reading consent

```java
api.getPlayerSession(playerId).ifPresent(session -> {
    session.consentedScopes();   // for example [game, screenshot]
    session.declinedScopes();    // for example [libraries]
    session.availableQueries();  // what the client answers right now
    session.clientVersion();     // empty until the player allows "version" or "game"
});
```

A scope you ask for that is in neither set has no answer yet. The player can change the answer at any time.

### A channel for your own mod (`haikyo:mod/<id>`)

```java
import java.nio.charset.StandardCharsets;

HaikyoApiProvider.get().ifPresent(api -> {
    api.registerModEndpoint("waypoints", "1", (playerId, modId, payload) -> {
        String json = new String(payload, StandardCharsets.UTF_8);
        if (json.contains("request_sync")) {
            byte[] reply = "{\"op\":\"sync\",\"markers\":[]}".getBytes(StandardCharsets.UTF_8);
            api.sendToPlayer(playerId, "waypoints", reply);
        }
    });
});
```

### Mods v2 API (`HaikyoModsApi`)

Plugins can feed the JEI, map and replay endpoints without touching the wire protocol. The API is available via
the Bukkit `ServicesManager` (`HaikyoModsApi.class`) and `HaikyoModsApiProvider` (Paper, Folia and Fabric).
Every entry is keyed by an `owner` string so a plugin can remove all of its data with `clearOwner(owner)`.

```java
import dev.haikyo.api.mods.HaikyoModsApi;
import dev.haikyo.api.mods.HaikyoModsApiProvider;
import dev.haikyo.api.mods.MapArea;
import dev.haikyo.api.mods.MapMarker;

HaikyoModsApiProvider.get().ifPresent(mods -> {
    // JEI: "server info" page and a custom recipe
    mods.jei().registerInfo("MyShop", "minecraft:diamond", java.util.Arrays.asList("Sold at /shop for $100"));

    // Map: a marker and a claim area, pushed live to every Haikyo client with map@1
    mods.map().upsertMarker("MyPlugin", new MapMarker("shop", "Shop", "minecraft:overworld", 120, 70, -40, "#FFAA00"));
    mods.map().upsertArea("MyClaims", new MapArea("claim-42", "Alice's base", "minecraft:overworld", "#33CC66",
            java.util.Arrays.asList(new double[]{0, 0}, new double[]{32, 0}, new double[]{32, 32}, new double[]{0, 32}), true));
    mods.map().sendPing(partyMembers, 10, 64, 10, "Party", "#FFD700");

    // Replay: timeline marker for everyone recording (e.g. match start)
    mods.replay().broadcastMarker("Match start", "#55FFFF");
});
```

Markers/areas registered through the API are kept in memory (re-register them on enable); markers added with
`/haikyo map` are persisted. WorldGuard/GriefPrevention regions are not imported automatically: claim plugins
(or a small bridge plugin) can publish their regions with `upsertArea`.

---

## 4. Moving from 0.6

| Removed | Use instead |
|---|---|
| `TrustLevel`, `getTrustLevel`, `isAttested`, `addTrustChangeListener` | Nothing. The plugin no longer judges players. `isHaikyoClient` says who answered the handshake |
| `shouldRelaxCheck`, `addExternalSignal`, `flagSuspect`, signal listeners | Your anticheat, on its own |
| `getLastIntegritySnapshot`, `registerIntegrityListener` | `queryGame` |
| Contexts `haikyo-attested` and `haikyo-trust` | `haikyo-client` |
