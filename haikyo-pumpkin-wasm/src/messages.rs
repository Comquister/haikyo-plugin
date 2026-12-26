//! Corpos dos canais `haikyo:*` (docs/servidor-protocolo.md, versão 2).

use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeMap;

pub const ADMIN_VERSION: u16 = 2;
pub const SCOPES: [&str; 5] = ["version", "game", "environment", "libraries", "screenshot"];

const MAX_REQUEST_ID_BYTES: usize = 64;
const MAX_TEXT_CHARS: usize = 512;
/// Teto de bibliotecas do protocolo; vale para qualquer lista ou objeto da resposta.
const MAX_ITEMS: usize = 1024;
const MAX_SCREENSHOT_BYTES: u32 = 1_048_576;

#[derive(Debug, Serialize)]
pub struct S2CHello<'a> {
    pub protocol_version: u16,
    pub server_role: &'a str,
    pub server_id: &'a str,
    pub plugin_version: &'a str,
    pub require_haikyo: bool,
    pub require_consent: bool,
    pub channels: BTreeMap<&'a str, u16>,
    pub mod_channels: Vec<String>,
    pub consent_scopes: &'a [String],
    pub download_url: &'a str,
}

#[derive(Debug, Deserialize)]
pub struct C2SHelloAck {
    pub protocol_version: u16,
    #[serde(default)]
    pub client_version: String,
    #[serde(default)]
    pub channel: String,
    #[serde(default)]
    pub channels: BTreeMap<String, u16>,
    #[serde(default)]
    pub consented_scopes: Vec<String>,
    #[serde(default)]
    pub declined_scopes: Vec<String>,
    #[serde(default)]
    pub queries: Vec<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RuleAction {
    Allow,
    Limit,
    Block,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ModRule {
    pub action: RuleAction,
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub params: BTreeMap<String, Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct S2CModsRules<'a> {
    pub rules: &'a BTreeMap<String, ModRule>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum QueryKind {
    Game,
    System,
    Libraries,
    Screenshot,
}

impl QueryKind {
    pub const ALL: [Self; 4] = [Self::Game, Self::System, Self::Libraries, Self::Screenshot];

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Game => "game",
            Self::System => "system",
            Self::Libraries => "libraries",
            Self::Screenshot => "screenshot",
        }
    }

    /// Escopo que a pessoa autoriza para esta consulta.
    pub fn scope(self) -> &'static str {
        match self {
            Self::System => "environment",
            other => other.as_str(),
        }
    }

    fn parse(name: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|kind| kind.as_str() == name)
    }
}

#[derive(Debug, Serialize)]
pub struct AdminRequest<'a> {
    pub request_id: String,
    pub kind: QueryKind,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub hwid_salt: Option<&'a str>,
    #[serde(flatten)]
    pub limits: Option<ScreenshotLimits>,
}

#[derive(Debug, Serialize)]
pub struct ScreenshotLimits {
    pub max_width: u16,
    pub max_height: u16,
    pub jpeg_quality: u8,
    pub max_bytes: u32,
}

impl<'a> AdminRequest<'a> {
    pub fn new(request_id: String, kind: QueryKind, hwid_salt: &'a str) -> Self {
        Self {
            request_id,
            kind,
            hwid_salt: (kind == QueryKind::System).then_some(hwid_salt),
            limits: (kind == QueryKind::Screenshot).then_some(ScreenshotLimits {
                max_width: 1280,
                max_height: 720,
                jpeg_quality: 75,
                max_bytes: MAX_SCREENSHOT_BYTES,
            }),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum QueryFailure {
    ConsentDeclined,
    RateLimited,
    Unsupported,
    Failed,
    /// Disse "ok", mas os dados não passaram na validação.
    Invalid(String),
}

impl QueryFailure {
    pub fn describe(&self) -> String {
        match self {
            Self::ConsentDeclined => "a pessoa não autorizou".into(),
            Self::RateLimited => "o cliente responde a cada tipo de consulta uma vez a cada 5 s (print: 10 s), e info e hwid \
                 usam a mesma. Tente de novo em alguns segundos"
                    .into(),
            Self::Unsupported => "o cliente não responde a esta consulta".into(),
            Self::Failed => "o cliente não conseguiu coletar os dados".into(),
            Self::Invalid(why) => format!("resposta inválida ({why})"),
        }
    }
}

#[derive(Debug)]
pub struct QueryReply {
    pub request_id: String,
    pub kind: QueryKind,
    pub result: Result<QueryData, QueryFailure>,
}

#[derive(Debug, PartialEq)]
pub enum QueryData {
    Game(GameData),
    System(SystemData),
    Libraries(LibrariesData),
    Screenshot(Screenshot),
}

#[derive(Debug, Default, PartialEq, Deserialize)]
#[serde(default)]
pub struct GameData {
    pub version: String,
    pub channel: String,
    pub minecraft: String,
    pub language: String,
    pub fps: u32,
    pub mods: BTreeMap<String, ModState>,
    pub options: BTreeMap<String, Value>,
    pub keybinds: BTreeMap<String, String>,
    pub resource_packs: Vec<String>,
    pub shader: ShaderState,
}

#[derive(Debug, Default, PartialEq, Deserialize)]
#[serde(default)]
pub struct ModState {
    pub enabled: bool,
    pub blocked: bool,
    pub params: BTreeMap<String, Value>,
}

#[derive(Debug, Default, PartialEq, Deserialize)]
#[serde(default)]
pub struct ShaderState {
    pub enabled: bool,
    pub pack: Option<String>,
}

#[derive(Debug, Default, PartialEq, Deserialize)]
#[serde(default)]
pub struct SystemData {
    pub os: String,
    pub os_version: String,
    pub arch: String,
    pub cpu: String,
    pub cores: u32,
    pub threads: u32,
    pub ram_gb: u32,
    pub storage: String,
    pub form: String,
    pub gpu: String,
    pub display: String,
    pub hwid: String,
}

#[derive(Debug, Default, PartialEq, Deserialize)]
#[serde(default)]
pub struct LibrariesData {
    pub platform: String,
    pub truncated: bool,
    pub libraries: Vec<LibraryInfo>,
}

#[derive(Debug, Default, PartialEq, Deserialize)]
#[serde(default)]
pub struct LibraryInfo {
    pub name: String,
    pub version: String,
    pub sha256: String,
    pub signature: String,
    pub signer: String,
    pub location: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Screenshot {
    pub width: u16,
    pub height: u16,
    pub image: Vec<u8>,
}

#[derive(Deserialize)]
#[serde(rename_all = "snake_case")]
enum QueryStatus {
    Ok,
    ConsentDeclined,
    RateLimited,
    Unsupported,
    Failed,
}

#[derive(Deserialize)]
struct RawQueryResponse {
    request_id: String,
    kind: String,
    status: QueryStatus,
    #[serde(default)]
    data: Option<Value>,
}

/// `0x05`: `Err` quando nem dá para saber de qual pedido é.
pub fn decode_query_response(body: &[u8]) -> Result<QueryReply, String> {
    let raw: RawQueryResponse = serde_json::from_slice(body).map_err(|e| e.to_string())?;
    check_request_id(&raw.request_id)?;
    let kind = QueryKind::parse(&raw.kind).ok_or("kind desconhecido")?;
    let result = match raw.status {
        QueryStatus::Ok => read_data(kind, raw.data).map_err(QueryFailure::Invalid),
        QueryStatus::ConsentDeclined => Err(QueryFailure::ConsentDeclined),
        QueryStatus::RateLimited => Err(QueryFailure::RateLimited),
        QueryStatus::Unsupported => Err(QueryFailure::Unsupported),
        QueryStatus::Failed => Err(QueryFailure::Failed),
    };
    Ok(QueryReply {
        request_id: raw.request_id,
        kind,
        result,
    })
}

fn check_request_id(id: &str) -> Result<(), String> {
    if id.is_empty() || id.len() > MAX_REQUEST_ID_BYTES {
        return Err("request_id fora de 1 a 64 bytes".into());
    }
    Ok(())
}

fn read_data(kind: QueryKind, data: Option<Value>) -> Result<QueryData, String> {
    let mut data = data.ok_or("sem data")?;
    clean(&mut data)?;
    match kind {
        QueryKind::Game => serde_json::from_value(data).map(QueryData::Game),
        QueryKind::System => serde_json::from_value(data).map(QueryData::System),
        QueryKind::Libraries => serde_json::from_value(data).map(QueryData::Libraries),
        QueryKind::Screenshot => return Err("o print vem no 0x04".into()),
    }
    .map_err(|e| e.to_string())
    .and_then(|data| match &data {
        QueryData::System(system) if !system.hwid.is_empty() && !is_sha256(&system.hwid) => {
            Err("hwid não tem 64 hex".into())
        }
        // Vazio é a DLL que o cliente não conseguiu ler.
        QueryData::Libraries(list)
            if list
                .libraries
                .iter()
                .any(|l| !l.sha256.is_empty() && !is_sha256(&l.sha256)) =>
        {
            Err("sha256 de biblioteca não tem 64 hex".into())
        }
        _ => Ok(data),
    })
}

fn is_sha256(text: &str) -> bool {
    text.len() == 64
        && text
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

/// Limita textos e listas e tira o que mexeria no chat ou no log de quem lê.
fn clean(value: &mut Value) -> Result<(), String> {
    match value {
        Value::String(text) => *text = clean_text(text)?,
        Value::Array(items) => {
            check_len(items.len())?;
            items.iter_mut().try_for_each(clean)?;
        }
        Value::Object(map) => {
            check_len(map.len())?;
            for (key, mut item) in std::mem::take(map) {
                clean(&mut item)?;
                map.insert(clean_text(&key)?, item);
            }
        }
        _ => {}
    }
    Ok(())
}

fn check_len(len: usize) -> Result<(), String> {
    if len > MAX_ITEMS {
        return Err(format!("{len} itens, o máximo é {MAX_ITEMS}"));
    }
    Ok(())
}

pub fn clean_text(text: &str) -> Result<String, String> {
    if text.chars().count() > MAX_TEXT_CHARS {
        return Err(format!("texto com mais de {MAX_TEXT_CHARS} caracteres"));
    }
    Ok(text
        .chars()
        .filter(|c| !c.is_control() && *c != '§')
        .collect())
}

/// `0x04`: binário com `lp_str` (tamanho `u16` BE e UTF-8) e inteiros BE.
pub fn decode_screenshot_response(body: &[u8]) -> Result<QueryReply, String> {
    let mut body = Reader(body);
    let request_id = body.text()?;
    check_request_id(&request_id)?;
    let status = body.take(1)?[0];
    body.text()?;
    let width = body.u16()?;
    let height = body.u16()?;
    let mime = body.text()?;
    let len = u32::from_be_bytes(body.take(4)?.try_into().map_err(|_| "tamanho cortado")?);
    if len > MAX_SCREENSHOT_BYTES {
        return Err("print acima de 1 MiB".into());
    }
    let image = body.take(len as usize)?;
    if !body.0.is_empty() {
        return Err("sobraram bytes depois do print".into());
    }
    let result = match status {
        0 if mime != "image/jpeg" || !image.starts_with(&[0xFF, 0xD8]) => {
            Err(QueryFailure::Invalid("a imagem não é JPEG".into()))
        }
        0 => Ok(QueryData::Screenshot(Screenshot {
            width,
            height,
            image: image.to_vec(),
        })),
        1 => Err(QueryFailure::ConsentDeclined),
        2 => Err(QueryFailure::RateLimited),
        3 => Err(QueryFailure::Failed),
        other => return Err(format!("status {other} desconhecido")),
    };
    Ok(QueryReply {
        request_id,
        kind: QueryKind::Screenshot,
        result,
    })
}

struct Reader<'a>(&'a [u8]);

impl<'a> Reader<'a> {
    fn take(&mut self, len: usize) -> Result<&'a [u8], String> {
        let (head, tail) = self.0.split_at_checked(len).ok_or("resposta cortada")?;
        self.0 = tail;
        Ok(head)
    }

    fn u16(&mut self) -> Result<u16, String> {
        let bytes = self.take(2)?;
        Ok(u16::from_be_bytes([bytes[0], bytes[1]]))
    }

    fn text(&mut self) -> Result<String, String> {
        let len = self.u16()?;
        String::from_utf8(self.take(len.into())?.to_vec()).map_err(|_| "UTF-8 inválido".into())
    }
}

impl QueryData {
    /// Texto para quem pediu. `full` (console) inclui as listas longas.
    pub fn describe(&self, full: bool) -> String {
        match self {
            Self::Game(game) => game.describe(full),
            Self::System(system) => system.describe(),
            Self::Libraries(list) => list.describe(full),
            Self::Screenshot(shot) => format!("{}x{}", shot.width, shot.height),
        }
    }
}

fn pairs<'a, V: std::fmt::Display + 'a>(map: impl IntoIterator<Item = (&'a String, V)>) -> String {
    list(map.into_iter().map(|(key, value)| format!("{key}={value}")))
}

fn list(items: impl IntoIterator<Item = String>) -> String {
    let text = items.into_iter().collect::<Vec<_>>().join(", ");
    if text.is_empty() {
        "nenhum".into()
    } else {
        text
    }
}

/// `Value` sem as aspas em volta dos textos.
fn plain(value: &Value) -> String {
    value.as_str().map_or_else(|| value.to_string(), Into::into)
}

impl GameData {
    fn describe(&self, full: bool) -> String {
        let mods = |keep: fn(&ModState) -> bool| {
            list(
                self.mods
                    .iter()
                    .filter(|(_, state)| keep(state))
                    .map(|(id, state)| {
                        if state.params.is_empty() {
                            return id.clone();
                        }
                        format!(
                            "{id} ({})",
                            pairs(state.params.iter().map(|(k, v)| (k, plain(v))))
                        )
                    }),
            )
        };
        let mut out = format!(
            "Haikyo {} ({}), Minecraft {}, idioma {}, {} fps",
            self.version, self.channel, self.minecraft, self.language, self.fps
        );
        out += &format!("\nMódulos ligados: {}", mods(|m| m.enabled));
        out += &format!("\nDesligados por este servidor: {}", mods(|m| m.blocked));
        out += &format!(
            "\nOpções: {}",
            pairs(self.options.iter().map(|(k, v)| (k, plain(v))))
        );
        out += &format!(
            "\nResource packs: {}",
            list(self.resource_packs.iter().cloned())
        );
        out += &format!(
            "\nShader: {} ({})",
            if self.shader.enabled {
                "ligado"
            } else {
                "desligado"
            },
            self.shader.pack.as_deref().unwrap_or("nenhum pack")
        );
        if full {
            out += &format!(
                "\nMódulos desligados: {}",
                mods(|m| !m.enabled && !m.blocked)
            );
            out += &format!("\nTeclas: {}", pairs(&self.keybinds));
        }
        out
    }
}

impl SystemData {
    /// O identificador fica de fora: ele tem comando e permissão próprios.
    fn describe(&self) -> String {
        format!(
            "{} ({}, {})\nCPU: {} ({} núcleos, {} threads), RAM: {} GB\nGPU: {}, tela {}\n\
             Disco: {}, tipo: {}",
            self.os_version,
            self.os,
            self.arch,
            self.cpu,
            self.cores,
            self.threads,
            self.ram_gb,
            self.gpu,
            self.display,
            self.storage,
            self.form
        )
    }
}

impl LibrariesData {
    fn describe(&self, full: bool) -> String {
        let count = |place: &str| {
            self.libraries
                .iter()
                .filter(|l| l.location == place)
                .count()
        };
        let mut out = format!(
            "{} bibliotecas ({}): {} do sistema, {} do jogo, {} de outro lugar{}",
            self.libraries.len(),
            self.platform,
            count("system"),
            count("game"),
            count("other"),
            if self.truncated {
                "; a lista veio cortada"
            } else {
                ""
            }
        );
        if !full {
            out += "\nDe outro lugar ou sem assinatura válida (o console mostra todas):";
        }
        for lib in &self.libraries {
            if full || lib.location == "other" || lib.signature != "valid" {
                out += &format!(
                    "\n{} {} | {} {} | {} | {}",
                    lib.name, lib.version, lib.signature, lib.signer, lib.location, lib.sha256
                );
            }
        }
        out
    }
}
