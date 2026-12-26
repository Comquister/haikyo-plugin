pub mod audit;
pub mod commands;
pub mod config;
pub mod framing;
pub mod messages;
pub mod screens;
pub mod session;
pub mod state;
#[cfg(test)]
mod tests;

use base64::Engine;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant, SystemTime};
use uuid::Uuid;

use pumpkin_plugin_api::{
    Context, EventHandler, Player, Plugin, PluginMetadata, Server,
    events::EventPriority,
    events::player::{PlayerCustomPayloadEvent, PlayerJoinEvent, PlayerLeaveEvent},
    events::server::ServerListPingEvent,
    logging::{LogLevel, log},
    permissions::FS_WRITE_DATA,
    register_plugin,
    scheduler::SchedulerExt,
    wit::pumpkin::plugin::event::{
        PlayerCustomPayloadEventData, PlayerJoinEventData, PlayerLeaveEventData,
        ServerListPingEventData,
    },
    wit::pumpkin::plugin::permission::{
        Permission, PermissionChild, PermissionDefault, PermissionLevel,
    },
    wit::pumpkin::plugin::player::{
        BedrockDisconnectReason, BedrockKickOptions, JavaKickOptions, SocketTeardownPolicy,
    },
    wit::pumpkin::plugin::text::TextComponent,
    wit::pumpkin::plugin::uuid::Uuid as WitUuid,
};

use crate::audit::AuditLogger;
use crate::config::{DATA_FOLDER, HaikyoConfig};
use crate::state::{Effect, HaikyoState, QueryCommand, Requester};

/// Onde o Pumpkin monta a pasta de dados do plugin (permissão `fs.write.data`).
const DATA: &str = "data";

pub struct Shared {
    state: Mutex<HaikyoState>,
    audit: AuditLogger,
    screens: PathBuf,
    screenshot_ttl: Duration,
}

impl Shared {
    fn state(&self) -> MutexGuard<'_, HaikyoState> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Fora da trava do estado: expulsar dispara o evento de saída, que volta a pegá-la.
    fn apply(&self, server: &Server, effects: Vec<Effect>) {
        for effect in effects {
            match effect {
                Effect::Send {
                    player,
                    channel,
                    frame,
                } => {
                    let player = server.get_player_by_uuid(to_wit(player));
                    if let Some(java) = player.and_then(|p| p.as_java()) {
                        java.send_custom_payload(channel, &frame);
                    }
                }
                Effect::Kick { player, reason } => {
                    if let Some(player) = server.get_player_by_uuid(to_wit(player)) {
                        kick(&player, &reason);
                    }
                }
                Effect::Tell { to, text } => tell(server, to, &text),
                Effect::SaveScreenshot { to, target, shot } => {
                    let text = match screens::save(&self.screens, &shot.image) {
                        Ok(name) => format!(
                            "Print de {target} ({}x{}) em {DATA_FOLDER}/screens/{name}, apagado em {} min.",
                            shot.width,
                            shot.height,
                            self.screenshot_ttl.as_secs() / 60
                        ),
                        Err(e) => format!("Print de {target} recebido, mas não foi salvo: {e}"),
                    };
                    tell(server, to, &text);
                }
                Effect::Audit {
                    actor,
                    action,
                    target,
                    details,
                } => {
                    self.audit.log_action(&actor, action, &target, &details);
                }
                Effect::SweepScreens => {
                    screens::sweep(&self.screens, SystemTime::now(), self.screenshot_ttl);
                }
                Effect::Warn(text) => log(LogLevel::Warn, &format!("[Haikyo] {text}")),
            }
        }
    }
}

fn from_wit(id: WitUuid) -> Uuid {
    Uuid::from_u64_pair(id.high, id.low)
}

fn to_wit(id: Uuid) -> WitUuid {
    let (high, low) = id.as_u64_pair();
    WitUuid { high, low }
}

fn kick(player: &Player, reason: &str) {
    if let Some(java) = player.as_java() {
        java.kick(JavaKickOptions {
            reason: TextComponent::text(reason),
            log_to_console: true,
            teardown_policy: SocketTeardownPolicy::Graceful,
        });
    } else if let Some(bedrock) = player.as_bedrock() {
        bedrock.kick(&BedrockKickOptions {
            reason: BedrockDisconnectReason::Kicked,
            message: reason.into(),
            skip_message: false,
            filtered_message: String::new(),
            log_to_console: true,
            teardown_policy: SocketTeardownPolicy::Graceful,
        });
    }
}

fn tell(server: &Server, to: Requester, text: &str) {
    match to {
        Requester::Console => log(LogLevel::Info, &format!("[Haikyo] {text}")),
        Requester::Player(player) => {
            if let Some(player) = server.get_player_by_uuid(to_wit(player)) {
                let text = TextComponent::text(&format!("§6[Haikyo]§r {text}"));
                player.send_system_message(text, false);
            }
        }
    }
}

struct Events(Arc<Shared>);

impl EventHandler<PlayerJoinEvent> for Events {
    fn handle(&self, server: Server, event: PlayerJoinEventData) -> PlayerJoinEventData {
        let player = from_wit(event.player.get_id());
        let effects = self
            .0
            .state()
            .join(player, event.player.get_name(), Instant::now());
        self.0.apply(&server, effects);
        event
    }
}

impl EventHandler<PlayerLeaveEvent> for Events {
    fn handle(&self, server: Server, event: PlayerLeaveEventData) -> PlayerLeaveEventData {
        let effects = self.0.state().leave(from_wit(event.player.get_id()));
        self.0.apply(&server, effects);
        event
    }
}

impl EventHandler<PlayerCustomPayloadEvent> for Events {
    fn handle(
        &self,
        server: Server,
        event: PlayerCustomPayloadEventData,
    ) -> PlayerCustomPayloadEventData {
        let player = from_wit(event.player.get_id());
        let effects = self.0.state().payload(player, &event.channel, &event.data);
        self.0.apply(&server, effects);
        event
    }
}

impl EventHandler<ServerListPingEvent> for Events {
    fn handle(&self, _: Server, mut event: ServerListPingEventData) -> ServerListPingEventData {
        let insertion = ping_insertion(&self.0.state().config);
        let marker = TextComponent::text("").insertion(&insertion);
        event.motd = event.motd.add_child(marker);
        event
    }
}

/// Marcador do MOTD que faz o cliente pedir a autorização antes de conectar.
fn ping_insertion(config: &HaikyoConfig) -> String {
    let payload = serde_json::json!({
        "v": 1,
        "role": config.server_role,
        "server_id": config.server_id,
        "require_haikyo": config.require_haikyo,
        "require_consent": config.require_consent,
        "scopes": config.consent_scopes,
    });
    let encoded = base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(payload.to_string());
    format!("haikyo:v1:{encoded}")
}

pub struct HaikyoWasmPlugin;

impl Plugin for HaikyoWasmPlugin {
    fn new() -> Self {
        Self
    }

    fn metadata(&self) -> PluginMetadata {
        PluginMetadata {
            name: "haikyo-pumpkin".into(),
            version: env!("CARGO_PKG_VERSION").into(),
            authors: vec!["Comquister".into()],
            description: "Haikyo Client official universal WebAssembly plugin for PumpkinMC".into(),
            dependencies: vec![],
            permissions: vec![FS_WRITE_DATA.into()],
        }
    }

    fn on_load(&self, context: Context) -> Result<(), String> {
        let data = Path::new(DATA);
        if !data.is_dir() {
            return Err(format!(
                "O Haikyo guarda a configuração, a auditoria e os prints na pasta do plugin. \
                 Libere a permissão {FS_WRITE_DATA}."
            ));
        }
        let config = HaikyoConfig::load(&data.join("config.toml"))?;
        let shared = Arc::new(Shared {
            audit: AuditLogger::new(data.join("audit.log")),
            screens: data.join("screens"),
            screenshot_ttl: Duration::from_secs(config.screenshot_ttl_secs),
            state: Mutex::new(HaikyoState::new(config)),
        });

        // Quem recebe `haikyo.admin` leva tudo: as consultas pelo prefixo, o status como filho.
        context.register_permission(&Permission {
            node: commands::PERMISSION.into(),
            description: "Permite usar o comando /haikyo".into(),
            default: PermissionDefault::Op(PermissionLevel::Two),
            children: vec![PermissionChild {
                node: commands::STATUS_PERMISSION.into(),
                value: true,
            }],
        })?;
        let queries = QueryCommand::ALL.map(|command| (command.permission(), command.name()));
        for (node, name) in [(commands::STATUS_PERMISSION, "status")]
            .into_iter()
            .chain(queries)
        {
            context.register_permission(&Permission {
                node: node.into(),
                description: format!("Permite usar /haikyo {name}"),
                default: PermissionDefault::Op(PermissionLevel::Two),
                children: vec![],
            })?;
        }
        context.register_command(
            commands::build_haikyo_command(&shared),
            commands::PERMISSION,
        );

        macro_rules! listen {
            ($event:ty, $blocking:expr) => {
                context
                    .register_event_handler::<$event, _>(
                        Events(Arc::clone(&shared)),
                        EventPriority::Normal,
                        $blocking,
                    )
                    .map_err(|e| e.to_string())?
            };
        }
        listen!(PlayerJoinEvent, false);
        listen!(PlayerLeaveEvent, false);
        listen!(PlayerCustomPayloadEvent, false);
        listen!(ServerListPingEvent, true);

        context.schedule_repeating_task(20, 20, move |server| {
            let effects = shared.state().tick(Instant::now());
            shared.apply(&server, effects);
        });
        Ok(())
    }
}

register_plugin!(HaikyoWasmPlugin);

#[cfg(test)]
mod ping_tests {
    use super::*;

    #[test]
    fn ping_announces_role_and_consent() {
        let config = HaikyoConfig {
            require_consent: true,
            ..HaikyoConfig::default()
        };
        let insertion = ping_insertion(&config);
        let encoded = insertion.strip_prefix("haikyo:v1:").expect("prefixo");
        let json = base64::engine::general_purpose::URL_SAFE_NO_PAD
            .decode(encoded)
            .expect("base64");
        assert_eq!(
            serde_json::from_slice::<serde_json::Value>(&json).expect("json"),
            serde_json::json!({
                "v": 1, "role": "standalone", "server_id": "pumpkin-server",
                "require_haikyo": false, "require_consent": true,
                "scopes": ["game", "environment", "libraries", "screenshot"],
            })
        );
    }
}
