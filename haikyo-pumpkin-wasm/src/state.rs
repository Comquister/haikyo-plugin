//! Regras do protocolo sem nada do Pumpkin: cada entrada devolve os efeitos que o `lib.rs` aplica.

use std::collections::{BTreeMap, HashMap};
use std::time::{Duration, Instant};
use uuid::Uuid;

use crate::config::HaikyoConfig;
use crate::framing::{DecodeResult, encode_unfragmented};
use crate::messages::{
    ADMIN_VERSION, AdminRequest, C2SHelloAck, QueryData, QueryKind, QueryReply, S2CHello,
    S2CModsRules, Screenshot, decode_query_response, decode_screenshot_response,
};
use crate::session::PlayerSession;

pub const CHANNEL_CONTROL: &str = "haikyo:control";
pub const CHANNEL_MODS: &str = "haikyo:mods";
pub const CHANNEL_ADMIN: &str = "haikyo:admin";

const PKT_HELLO: u8 = 0x01;
const PKT_HELLO_ACK: u8 = 0x02;
const PKT_MODS_RULES: u8 = 0x01;
const PKT_ADMIN_REQUEST: u8 = 0x01;
const PKT_SCREENSHOT_RESPONSE: u8 = 0x04;
const PKT_QUERY_RESPONSE: u8 = 0x05;

const SWEEP_EVERY: Duration = Duration::from_secs(60);

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Requester {
    Console,
    Player(Uuid),
}

/// Subcomandos do `/haikyo` que consultam o cliente, com os nomes do plugin Java.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum QueryCommand {
    Info,
    Dlls,
    Hwid,
    Screenshot,
}

impl QueryCommand {
    pub const ALL: [Self; 4] = [Self::Info, Self::Dlls, Self::Hwid, Self::Screenshot];

    pub fn name(self) -> &'static str {
        match self {
            Self::Info => "info",
            Self::Dlls => "dlls",
            Self::Hwid => "hwid",
            Self::Screenshot => "screenshot",
        }
    }

    pub fn permission(self) -> &'static str {
        match self {
            Self::Info => "haikyo-pumpkin:haikyo.admin.info",
            Self::Dlls => "haikyo-pumpkin:haikyo.admin.dlls",
            Self::Hwid => "haikyo-pumpkin:haikyo.admin.hwid",
            Self::Screenshot => "haikyo-pumpkin:haikyo.admin.screenshot",
        }
    }

    /// O cliente limita a frequência por tipo, então as duas do `info` não se atrapalham.
    fn kinds(self) -> &'static [QueryKind] {
        match self {
            Self::Info => &[QueryKind::Game, QueryKind::System],
            Self::Dlls => &[QueryKind::Libraries],
            Self::Hwid => &[QueryKind::System],
            Self::Screenshot => &[QueryKind::Screenshot],
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub enum Effect {
    Send {
        player: Uuid,
        channel: &'static str,
        frame: Vec<u8>,
    },
    Kick {
        player: Uuid,
        reason: String,
    },
    Tell {
        to: Requester,
        text: String,
    },
    SaveScreenshot {
        to: Requester,
        target: String,
        shot: Screenshot,
    },
    /// Quem, o quê e sobre quem. Nunca o que o cliente respondeu.
    Audit {
        actor: String,
        action: &'static str,
        target: String,
        details: String,
    },
    SweepScreens,
    Warn(String),
}

struct PendingQuery {
    player: Uuid,
    target: String,
    command: QueryCommand,
    kind: QueryKind,
    to: Requester,
    actor: String,
    deadline: Instant,
}

impl PendingQuery {
    fn title(&self) -> String {
        let command = self.command.name();
        if self.command == QueryCommand::Info {
            return format!("{command} ({}) de {}", self.kind.as_str(), self.target);
        }
        format!("{command} de {}", self.target)
    }

    fn audit(&self, action: &'static str, details: &str) -> Effect {
        Effect::Audit {
            actor: self.actor.clone(),
            action,
            target: self.target.clone(),
            details: format!("{} {details}", self.kind.as_str()),
        }
    }

    fn unanswered(&self, action: &'static str, why: &str) -> [Effect; 2] {
        let text = format!("{}: {why}", self.title());
        [
            self.audit(action, "sem resposta"),
            Effect::Tell { to: self.to, text },
        ]
    }
}

pub struct HaikyoState {
    pub config: HaikyoConfig,
    pub sessions: HashMap<Uuid, PlayerSession>,
    pending: HashMap<String, PendingQuery>,
    last_sweep: Option<Instant>,
}

impl HaikyoState {
    pub fn new(config: HaikyoConfig) -> Self {
        Self {
            config,
            sessions: HashMap::new(),
            pending: HashMap::new(),
            last_sweep: None,
        }
    }

    pub fn join(&mut self, player: Uuid, username: String, now: Instant) -> Vec<Effect> {
        self.sessions
            .insert(player, PlayerSession::new(username, now));
        let hello = S2CHello {
            protocol_version: 1,
            server_role: &self.config.server_role,
            server_id: &self.config.server_id,
            plugin_version: env!("CARGO_PKG_VERSION"),
            require_haikyo: self.config.require_haikyo,
            require_consent: self.config.require_consent,
            channels: BTreeMap::from([
                ("control", 1),
                ("mods", 1),
                ("admin", ADMIN_VERSION),
                ("voice", 1),
            ]),
            mod_channels: vec![],
            consent_scopes: &self.config.consent_scopes,
            download_url: "https://haikyo.conquister.net",
        };
        vec![send(player, CHANNEL_CONTROL, PKT_HELLO, &hello)]
    }

    pub fn leave(&mut self, player: Uuid) -> Vec<Effect> {
        self.sessions.remove(&player);
        self.take_pending(|query| query.player == player)
            .iter()
            .flat_map(|query| query.unanswered("query_cancelled", "saiu antes de responder"))
            .collect()
    }

    pub fn payload(&mut self, player: Uuid, channel: &str, data: &[u8]) -> Vec<Effect> {
        if channel != CHANNEL_CONTROL && channel != CHANNEL_ADMIN {
            return vec![];
        }
        let Some(session) = self.sessions.get_mut(&player) else {
            return vec![];
        };
        let result = match session.reassembler.process_incoming(data) {
            Ok(DecodeResult::Complete(frame)) => match (channel, frame.pkt_type) {
                (CHANNEL_CONTROL, PKT_HELLO_ACK) => self.hello_ack(player, &frame.body),
                (CHANNEL_ADMIN, PKT_QUERY_RESPONSE) => {
                    decode_query_response(&frame.body).map(|reply| self.reply(player, reply))
                }
                (CHANNEL_ADMIN, PKT_SCREENSHOT_RESPONSE) => {
                    decode_screenshot_response(&frame.body).map(|reply| self.reply(player, reply))
                }
                _ => Ok(vec![]),
            },
            Ok(DecodeResult::Pending | DecodeResult::Ignored(_)) => Ok(vec![]),
            Err(error) => Err(error),
        };
        result.unwrap_or_else(|error| {
            // O erro do serde repete texto do cliente.
            let error: String = error
                .chars()
                .filter(|c| !c.is_control())
                .take(200)
                .collect();
            vec![Effect::Warn(format!(
                "Pacote inválido de {player} em {channel}: {error}"
            ))]
        })
    }

    fn hello_ack(&mut self, player: Uuid, body: &[u8]) -> Result<Vec<Effect>, String> {
        let ack: C2SHelloAck = serde_json::from_slice(body).map_err(|e| e.to_string())?;
        let Some(session) = self.sessions.get_mut(&player) else {
            return Ok(vec![]);
        };
        if ack.protocol_version != 1 {
            return Ok(vec![]);
        }
        let first = !session.is_haikyo;
        session.apply_ack(&ack);

        let mut effects = vec![];
        if first {
            let rules = S2CModsRules {
                rules: &self.config.rules,
            };
            effects.push(send(player, CHANNEL_MODS, PKT_MODS_RULES, &rules));
        }
        let declined = self
            .config
            .consent_scopes
            .iter()
            .any(|s| session.declined.contains(&**s));
        if self.config.require_consent && declined {
            session.kicked = true;
            effects.push(Effect::Kick {
                player,
                reason: self.config.consent_kick_message.clone(),
            });
        }
        Ok(effects)
    }

    /// Só vale a resposta do jogador perguntado, com o id e o tipo do pedido.
    fn reply(&mut self, player: Uuid, reply: QueryReply) -> Vec<Effect> {
        let matches = |query: &PendingQuery| query.player == player && query.kind == reply.kind;
        if !self.pending.get(&reply.request_id).is_some_and(matches) {
            return vec![];
        }
        let Some(query) = self.pending.remove(&reply.request_id) else {
            return vec![];
        };
        let title = query.title();
        let (status, answer) = match reply.result {
            Ok(QueryData::Screenshot(shot)) => {
                let target = query.target.clone();
                (
                    "ok",
                    Effect::SaveScreenshot {
                        to: query.to,
                        target,
                        shot,
                    },
                )
            }
            Ok(QueryData::System(system)) if query.command == QueryCommand::Hwid => {
                let text = if system.hwid.is_empty() {
                    format!("{title}: o cliente não informou o identificador")
                } else {
                    format!(
                        "{title}: {}\nPCs iguais dão o mesmo valor; não use sozinho para banir.",
                        system.hwid
                    )
                };
                ("ok", Effect::Tell { to: query.to, text })
            }
            Ok(data) => {
                let text = data.describe(query.to == Requester::Console);
                (
                    "ok",
                    Effect::Tell {
                        to: query.to,
                        text: format!("{title}\n{text}"),
                    },
                )
            }
            Err(failure) => {
                let text = format!("{title}: {}", failure.describe());
                ("sem dados", Effect::Tell { to: query.to, text })
            }
        };
        vec![query.audit("query_reply", status), answer]
    }

    /// `Err` traz o texto para quem pediu, sem nada enviado ao jogador. Se só parte do comando dá para
    /// pedir, o resto vira um aviso.
    pub fn start_query(
        &mut self,
        target: &str,
        command: QueryCommand,
        to: Requester,
        actor: &str,
        now: Instant,
    ) -> Result<Vec<Effect>, String> {
        let (player, session) = self
            .find(target)
            .ok_or_else(|| format!("Jogador {target} não está online."))?;
        let target = session.username.clone();
        let mut allowed = vec![];
        let mut refused = vec![];
        for kind in command.kinds() {
            let scope = kind.scope();
            if !self.config.consent_scopes.iter().any(|s| s == scope) {
                refused.push(format!(
                    "Este servidor não pede \"{scope}\". Inclua em consent_scopes no config.toml."
                ));
            } else if let Some(why) = session.refusal(*kind) {
                refused.push(format!("{target} {why}."));
            } else {
                allowed.push(*kind);
            }
        }
        refused.dedup();
        if allowed.is_empty() {
            return Err(refused.join("\n"));
        }

        let mut effects: Vec<_> = refused
            .into_iter()
            .map(|text| Effect::Tell { to, text })
            .collect();
        let timeout = Duration::from_secs(self.config.query_timeout_secs.clamp(1, 300));
        for kind in allowed {
            let query = PendingQuery {
                player,
                target: target.clone(),
                command,
                kind,
                to,
                actor: actor.into(),
                deadline: now + timeout,
            };
            let request_id = Uuid::new_v4().simple().to_string();
            let request = AdminRequest::new(request_id.clone(), kind, self.config.hwid_salt());
            effects.push(query.audit("query_request", "enviada"));
            effects.push(send(player, CHANNEL_ADMIN, PKT_ADMIN_REQUEST, &request));
            self.pending.insert(request_id, query);
        }
        Ok(effects)
    }

    pub fn find(&self, username: &str) -> Option<(Uuid, &PlayerSession)> {
        self.sessions
            .iter()
            .find(|(_, session)| session.username.eq_ignore_ascii_case(username))
            .map(|(player, session)| (*player, session))
    }

    /// Texto do `/haikyo status [jogador]`. Sem jogador, lista quem usa o Haikyo.
    pub fn status(&self, target: Option<&str>) -> String {
        if let Some(target) = target {
            return self.find(target).map_or_else(
                || format!("Jogador {target} não está online."),
                |(_, session)| session.summary(),
            );
        }
        let mut lines: Vec<_> = self
            .sessions
            .values()
            .filter(|session| session.is_haikyo)
            .map(PlayerSession::summary)
            .collect();
        lines.sort();
        let online = self.sessions.len();
        lines.insert(0, format!("Online: {online} | Haikyo: {}", lines.len()));
        lines.join("\n")
    }

    /// Chamado a cada segundo: prazos das consultas e do `hello_ack`, e limpeza dos prints.
    pub fn tick(&mut self, now: Instant) -> Vec<Effect> {
        let mut effects: Vec<_> = self
            .take_pending(|query| now >= query.deadline)
            .iter()
            .flat_map(|query| query.unanswered("query_timeout", "não respondeu a tempo"))
            .collect();
        if self.config.require_haikyo {
            let timeout = Duration::from_secs(self.config.hello_timeout_secs.max(3));
            for (player, session) in &mut self.sessions {
                let late = now.saturating_duration_since(session.joined_at) >= timeout;
                if late && !session.is_haikyo && !session.kicked {
                    session.kicked = true;
                    let reason = self.config.kick_message.clone();
                    effects.push(Effect::Kick {
                        player: *player,
                        reason,
                    });
                }
            }
        }
        if self
            .last_sweep
            .is_none_or(|last| now.saturating_duration_since(last) >= SWEEP_EVERY)
        {
            self.last_sweep = Some(now);
            effects.push(Effect::SweepScreens);
        }
        effects
    }

    fn take_pending(&mut self, done: impl Fn(&PendingQuery) -> bool) -> Vec<PendingQuery> {
        self.pending
            .extract_if(|_, query| done(query))
            .map(|(_, query)| query)
            .collect()
    }
}

fn send(player: Uuid, channel: &'static str, pkt_type: u8, body: &impl serde::Serialize) -> Effect {
    let body = serde_json::to_vec(body).unwrap_or_default();
    Effect::Send {
        player,
        channel,
        frame: encode_unfragmented(pkt_type, &body),
    }
}
