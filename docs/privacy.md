# Privacy & Data Protection Notice (LGPD / GDPR)

What the **Haikyo Server Plugin / Mod** processes, and what server owners should tell their players under privacy laws such as **LGPD (Brazil)** and **GDPR (EU/EEA)**.

## The player decides

The Haikyo Client sends none of the data below before the player accepts it on the consent screen. The server cannot skip that screen.

- The screen lists what the server asks for: `version`, `game`, `environment`, `libraries`, `screenshot`. The player accepts or declines the whole list.
- The answer is saved per network. On a standalone server it is valid for the address the player connected to plus the `server-id`. On a proxy and the servers behind it, it is valid for the connected address, so one answer covers the whole network.
- A new scope on a server that was already accepted opens the screen again, only with what is missing.
- The player can revoke an answer in the Haikyo menu at any time.
- With `require-consent: true`, declining means leaving the server. The screen says so.
- Every screenshot shows a notice on the player's screen, and the server cannot turn it off. The other queries show one the first time each kind is asked in a connection.

## Data processed by this plugin

| Data | Scope | Purpose | Kept |
|---|---|---|---|
| Player UUID, release channel, consent answers | none | Handshake | In memory, until the player leaves |
| Client version | `version` or `game` | Status and support | In memory, until the player leaves |
| Minecraft version, language, FPS, modules, options, key binds, resource packs, shader (`/haikyo info`) | `game` | Support and server rules | Shown to whoever asked. Not stored |
| System, CPU, RAM, GPU, storage type, display (`/haikyo info`) | `environment` | Support | Shown to whoever asked. Not stored |
| Hardware id (`/haikyo hwid`) | `environment` | Hint about accounts on similar PCs | Shown to whoever asked. Not stored |
| Libraries loaded in the game: name, version, SHA-256, signature, signer, location type (`/haikyo dlls`) | `libraries` | Finding what is loaded in the game | File in `libraries/`, deleted after `audit-retention-days` (30 days by default) |
| One frame of the game (`/haikyo screenshot`) | `screenshot` | Checking what the game shows | File in `screens/`, or your `upload` endpoint. The plugin deletes its file after `ttl-seconds` (1 hour by default) |
| `audit.log`: time, who asked, about whom, which query | none | Accountability of staff | Lines are deleted after `audit-retention-days`. Never has the answer |
| Voice moderation state | none | Mute and range with Simple Voice Chat | In memory. No audio is recorded |

Other plugins on your server can ask through the API. They follow the same consent and the same `audit.log`, but what they do with the answer is up to them.

About the hardware id: the client makes it from the PC parts, the address the player typed and your salt. Two servers cannot get the same one. It has no serial number, machine name or user name, and it does not identify a person: PCs with the same parts share it.

## What this plugin does not collect

- No typed text or keystrokes.
- No picture of the desktop or of another window.
- No other processes, and no files or folders of the player. Library paths are never sent.
- No accounts, tokens, saved addresses or server lists.
- No audio.
- No global ban list and no telemetry to third parties.

## Responsibilities of server owners

You are the **data controller** for what is stored on your server (`audit.log`, `libraries/` and `screens/`):

1. Tell players in your rules or privacy policy which `consent-scopes` you ask for and why.
2. Ask only for what you use. Take the rest out of `consent-scopes`.
3. Keep `admin.screenshot.ttl-seconds` and `admin.audit-retention-days` short.
4. Protect `admin.screenshot.upload.auth-header`, and give `haikyo.admin.*` only to trusted staff.
5. Use HTTPS when you enable `admin.screenshot.builtin.public-url` or `upload`.
6. Answer access and deletion requests from players.
7. Do not punish a player on this data alone. It comes from the client, and a modified client can lie.
