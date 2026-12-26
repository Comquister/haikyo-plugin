use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::Path;

use crate::messages::{ModRule, SCOPES};

/// Pasta de dados que o Pumpkin dá ao plugin, como quem administra o servidor a vê.
pub const DATA_FOLDER: &str = "plugins/data/haikyo-pumpkin";

/// Gravado na primeira vez; um teste garante que é igual a `HaikyoConfig::default()`.
pub const DEFAULT_CONFIG: &str = include_str!("default_config.toml");

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct HaikyoConfig {
    pub server_role: String,
    pub server_id: String,
    pub require_haikyo: bool,
    pub hello_timeout_secs: u64,
    pub kick_message: String,
    pub require_consent: bool,
    pub consent_kick_message: String,
    pub consent_scopes: Vec<String>,
    pub hwid_salt: String,
    pub query_timeout_secs: u64,
    pub screenshot_ttl_secs: u64,
    pub rules: BTreeMap<String, ModRule>,
}

impl Default for HaikyoConfig {
    fn default() -> Self {
        Self {
            server_role: "standalone".into(),
            server_id: "pumpkin-server".into(),
            require_haikyo: false,
            hello_timeout_secs: 15,
            kick_message: "Este servidor pede o Haikyo Client (https://haikyo.conquister.net)"
                .into(),
            require_consent: false,
            consent_kick_message: "Este servidor pede autorização para as consultas do Haikyo. \
                                   Entre de novo e aceite na tela do cliente."
                .into(),
            consent_scopes: ["game", "environment", "libraries", "screenshot"]
                .map(String::from)
                .to_vec(),
            hwid_salt: String::new(),
            query_timeout_secs: 30,
            screenshot_ttl_secs: 3600,
            rules: BTreeMap::new(),
        }
    }
}

impl HaikyoConfig {
    /// Lê `path`, criando com o padrão se não existir. Arquivo inválido é erro: usar o padrão no
    /// lugar desligaria o `require_haikyo` sem ninguém perceber.
    pub fn load(path: &Path) -> Result<Self, String> {
        let shown = format!("{DATA_FOLDER}/config.toml");
        if !path.exists() {
            std::fs::write(path, DEFAULT_CONFIG)
                .map_err(|e| format!("não foi possível criar {shown}: {e}"))?;
        }
        let text = std::fs::read_to_string(path)
            .map_err(|e| format!("não foi possível ler {shown}: {e}"))?;
        let config: Self = toml::from_str(&text).map_err(|e| format!("{shown} inválido: {e}"))?;
        if let Some(scope) = config
            .consent_scopes
            .iter()
            .find(|s| !SCOPES.contains(&s.as_str()))
        {
            return Err(format!(
                "{shown} inválido: consent_scopes tem \"{scope}\"; use {}",
                SCOPES.join(", ")
            ));
        }
        Ok(config)
    }

    pub fn hwid_salt(&self) -> &str {
        if self.hwid_salt.is_empty() {
            &self.server_id
        } else {
            &self.hwid_salt
        }
    }
}
