use std::collections::BTreeSet;
use std::time::Instant;

use crate::framing::Reassembler;
use crate::messages::{C2SHelloAck, QueryKind, SCOPES, clean_text};

/// O que o cliente disse de si. Nada aqui é prova: o protocolo é aberto.
#[derive(Debug)]
pub struct PlayerSession {
    pub username: String,
    pub joined_at: Instant,
    pub is_haikyo: bool,
    pub kicked: bool,
    pub client_version: String,
    pub channel: String,
    pub admin_version: u16,
    pub consented: BTreeSet<&'static str>,
    pub declined: BTreeSet<&'static str>,
    pub queries: Vec<QueryKind>,
    pub reassembler: Reassembler,
}

impl PlayerSession {
    pub fn new(username: String, now: Instant) -> Self {
        Self {
            username,
            joined_at: now,
            is_haikyo: false,
            kicked: false,
            client_version: String::new(),
            channel: String::new(),
            admin_version: 0,
            consented: BTreeSet::new(),
            declined: BTreeSet::new(),
            queries: Vec::new(),
            reassembler: Reassembler::new(),
        }
    }

    /// O `hello_ack` vem de novo a cada resposta ou revogação e substitui o anterior.
    pub fn apply_ack(&mut self, ack: &C2SHelloAck) {
        let known = |scopes: &[String]| {
            SCOPES
                .into_iter()
                .filter(|scope| scopes.iter().any(|s| s == scope))
                .collect()
        };
        self.is_haikyo = true;
        self.client_version = clean_text(&ack.client_version).unwrap_or_default();
        self.channel = clean_text(&ack.channel).unwrap_or_default();
        self.admin_version = ack.channels.get("admin").copied().unwrap_or(0);
        self.consented = known(&ack.consented_scopes);
        self.declined = known(&ack.declined_scopes);
        self.queries = QueryKind::ALL
            .into_iter()
            .filter(|kind| ack.queries.iter().any(|q| q == kind.as_str()))
            .collect();
    }

    /// Por que esta consulta não adianta agora, ou `None` se dá para pedir.
    pub fn refusal(&self, kind: QueryKind) -> Option<String> {
        if !self.is_haikyo {
            return Some("não está usando o Haikyo Client".into());
        }
        let scope = kind.scope();
        match self.admin_version {
            0 => Some("está com um cliente que não aceita consultas".into()),
            // Até a v0.1.48 o cliente não diz o que responde; ele mesmo recusa se for o caso.
            1 if kind == QueryKind::Screenshot => None,
            1 => Some("está com um cliente antigo, que só responde ao print".into()),
            _ if self.queries.contains(&kind) => None,
            _ if self.declined.contains(scope) => Some(format!("recusou \"{scope}\"")),
            _ if self.consented.contains(scope) => Some(format!(
                "autorizou \"{scope}\", mas o cliente não responde a esta consulta no sistema dele"
            )),
            _ => Some(format!("ainda não respondeu se autoriza \"{scope}\"")),
        }
    }

    /// Uma linha do `/haikyo status`.
    pub fn summary(&self) -> String {
        if !self.is_haikyo {
            return format!("{}: sem o Haikyo Client", self.username);
        }
        let or_dash = |text: &str| {
            if text.is_empty() {
                "-".into()
            } else {
                text.to_owned()
            }
        };
        let list = |scopes: &BTreeSet<&str>| {
            or_dash(&scopes.iter().copied().collect::<Vec<_>>().join(", "))
        };
        let kinds: Vec<_> = QueryKind::ALL
            .into_iter()
            .filter(|kind| self.refusal(*kind).is_none())
            .map(QueryKind::as_str)
            .collect();
        format!(
            "{}: Haikyo {} ({}) | Aceitou: {} | Recusou: {} | Responde: {}",
            self.username,
            or_dash(&self.client_version),
            or_dash(&self.channel),
            list(&self.consented),
            list(&self.declined),
            or_dash(&kinds.join(", "))
        )
    }
}
