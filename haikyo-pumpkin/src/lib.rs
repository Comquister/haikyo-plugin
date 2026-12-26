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

// Aliases para os macros de plugin do Pumpkin que esperam `pumpkin::plugin::...`
pub use pumpkin_core as pumpkin;

use std::path::PathBuf;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant, SystemTime};

use pumpkin_api_macros::{plugin_impl, plugin_method};
use pumpkin_core::net::DisconnectReason;
use pumpkin_core::plugin::api::events::player::{
    PlayerCustomPayloadEvent, PlayerJoinEvent, PlayerLeaveEvent,
};
use pumpkin_core::plugin::api::events::server::server_tick_start::ServerTickStartEvent;
use pumpkin_core::plugin::api::{Context, EventPriority};
use pumpkin_core::plugin::{BoxFuture, EventHandler};
use pumpkin_core::server::Server;
use pumpkin_protocol::java::client::play::CCustomPayload;
use pumpkin_util::text::TextComponent;

use crate::audit::AuditLogger;
use crate::config::{DATA_FOLDER, HaikyoConfig};
use crate::state::{Effect, HaikyoState, Requester};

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
                    let player = server.get_player_by_uuid(player);
                    if let Some(client) = player.as_ref().and_then(|p| p.client.java()) {
                        client.try_send_packet(&CCustomPayload::new(channel, &frame));
                    }
                }
                Effect::Kick { player, reason } => {
                    if let Some(player) = server.get_player_by_uuid(player) {
                        player.kick(DisconnectReason::Kicked, &TextComponent::text(reason));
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
                Effect::Warn(text) => tracing::warn!("[Haikyo] {text}"),
            }
        }
    }
}

fn tell(server: &Server, to: Requester, text: &str) {
    match to {
        Requester::Console => tracing::info!("[Haikyo] {text}"),
        Requester::Player(player) => {
            if let Some(player) = server.get_player_by_uuid(player) {
                player.send_system_message(&TextComponent::text(format!("§6[Haikyo]§r {text}")));
            }
        }
    }
}

struct Events(Arc<Shared>);

impl EventHandler<PlayerJoinEvent> for Events {
    fn handle<'a>(
        &'a self,
        server: &'a Arc<Server>,
        event: &'a PlayerJoinEvent,
    ) -> BoxFuture<'a, ()> {
        Box::pin(async move {
            let profile = &event.player.gameprofile;
            let effects = self
                .0
                .state()
                .join(profile.id, profile.name.clone(), Instant::now());
            self.0.apply(server, effects);
        })
    }
}

impl EventHandler<PlayerLeaveEvent> for Events {
    fn handle<'a>(
        &'a self,
        server: &'a Arc<Server>,
        event: &'a PlayerLeaveEvent,
    ) -> BoxFuture<'a, ()> {
        Box::pin(async move {
            let effects = self.0.state().leave(event.player.gameprofile.id);
            self.0.apply(server, effects);
        })
    }
}

impl EventHandler<PlayerCustomPayloadEvent> for Events {
    fn handle<'a>(
        &'a self,
        server: &'a Arc<Server>,
        event: &'a PlayerCustomPayloadEvent,
    ) -> BoxFuture<'a, ()> {
        Box::pin(async move {
            let player = event.player.gameprofile.id;
            let effects = self.0.state().payload(player, &event.channel, &event.data);
            self.0.apply(server, effects);
        })
    }
}

impl EventHandler<ServerTickStartEvent> for Events {
    fn handle<'a>(
        &'a self,
        server: &'a Arc<Server>,
        event: &'a ServerTickStartEvent,
    ) -> BoxFuture<'a, ()> {
        Box::pin(async move {
            if event.tick % 20 == 0 {
                let effects = self.0.state().tick(Instant::now());
                self.0.apply(server, effects);
            }
        })
    }
}

// `#[plugin_impl]` só enxerga os `#[plugin_method]` que vêm antes dele no arquivo.
#[plugin_method]
async fn on_load(&self, context: Arc<Context>) -> Result<(), String> {
    context.init_log();
    let data = context.get_data_folder();
    let config = HaikyoConfig::load(&data.join("config.toml"))?;
    let shared = Arc::new(Shared {
        audit: AuditLogger::new(data.join("audit.log")),
        screens: data.join("screens"),
        screenshot_ttl: Duration::from_secs(config.screenshot_ttl_secs),
        state: Mutex::new(HaikyoState::new(config)),
    });

    for permission in commands::permissions() {
        context.register_permission(permission)?;
    }
    context.register_command(
        commands::build_haikyo_command(&shared),
        commands::PERMISSION,
    );

    let events = Arc::new(Events(shared));
    let priority = EventPriority::Normal;
    context.register_event::<PlayerJoinEvent, _>(Arc::clone(&events), priority.clone(), false);
    context.register_event::<PlayerLeaveEvent, _>(Arc::clone(&events), priority.clone(), false);
    context.register_event::<PlayerCustomPayloadEvent, _>(
        Arc::clone(&events),
        priority.clone(),
        false,
    );
    context.register_event::<ServerTickStartEvent, _>(events, priority, false);

    tracing::info!("[Haikyo] Plugin carregado.");
    Ok(())
}

#[plugin_impl]
pub struct HaikyoPlugin {}

impl HaikyoPlugin {
    pub fn new() -> Self {
        Self {}
    }
}

impl Default for HaikyoPlugin {
    fn default() -> Self {
        Self::new()
    }
}
