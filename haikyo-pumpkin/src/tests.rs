//! Testes do protocolo versão 2 contra os vetores gerados pelo cliente e das regras de `state.rs`.

use base64::Engine;
use serde_json::{Value, json};
use std::path::PathBuf;
use std::time::{Duration, Instant, SystemTime};
use uuid::Uuid;

use crate::audit::AuditLogger;
use crate::config::{DEFAULT_CONFIG, HaikyoConfig};
use crate::framing::{DecodeResult, Reassembler, encode_fragmented, encode_unfragmented};
use crate::messages::{
    AdminRequest, C2SHelloAck, QueryData, QueryFailure, QueryKind, S2CModsRules,
    decode_query_response, decode_screenshot_response,
};
use crate::screens;
use crate::state::{Effect, HaikyoState, QueryCommand, Requester};

const VECTORS: &str = include_str!("../../haikyo-core/src/test/resources/protocol_vectors_v2.json");

fn vectors() -> Value {
    serde_json::from_str(VECTORS).expect("vetores em JSON")
}

fn packet(name: &str) -> Value {
    let packet = vectors()["packets"][name].take();
    assert!(packet.is_object(), "vetor {name} não existe");
    packet
}

fn unhex(value: &Value) -> Vec<u8> {
    hex::decode(value.as_str().expect("texto hex")).expect("hex válido")
}

fn hex_list(value: &Value) -> Vec<Vec<u8>> {
    value.as_array().expect("lista").iter().map(unhex).collect()
}

fn complete(result: Result<DecodeResult, String>) -> (u8, Vec<u8>) {
    match result {
        Ok(DecodeResult::Complete(frame)) => (frame.pkt_type, frame.body),
        other => panic!("esperava quadro completo, veio {other:?}"),
    }
}

fn body_of(name: &str) -> Vec<u8> {
    let frame = unhex(&packet(name)["frame_hex"]);
    complete(Reassembler::new().process_incoming(&frame)).1
}

// ---------------------------------------------------------------- codecs

#[test]
fn json_packets_match_the_vectors() {
    let packets = vectors()["packets"].take();
    let mut checked = 0;
    for (name, packet) in packets.as_object().expect("pacotes") {
        let Some(body) = packet["body_utf8"].as_str() else {
            continue;
        };
        let pkt_type = packet["packet_type"].as_u64().expect("tipo") as u8;
        let frame = unhex(&packet["frame_hex"]);
        assert_eq!(
            encode_unfragmented(pkt_type, body.as_bytes()),
            frame,
            "{name}"
        );
        let decoded = complete(Reassembler::new().process_incoming(&frame));
        assert_eq!(decoded, (pkt_type, body.as_bytes().to_vec()), "{name}");
        assert_eq!(
            serde_json::from_str::<Value>(body).expect(name),
            packet["json"],
            "{name}"
        );
        checked += 1;
    }
    assert!(checked >= 14, "só {checked} pacotes JSON nos vetores");
}

#[test]
fn newer_envelope_is_ignored() {
    let frame = unhex(&packet("higher_protocol_version")["frame_hex"]);
    let result = Reassembler::new().process_incoming(&frame);
    assert!(matches!(result, Ok(DecodeResult::Ignored(_))), "{result:?}");
}

#[test]
fn small_message_reassembles_in_any_order() {
    let v = vectors()["fragmentation"]["small_3_fragments"].take();
    let payload = unhex(&v["payload_hex"]);
    let frames = hex_list(&v["frames_hex"]);
    let pkt_type = v["packet_type"].as_u64().expect("tipo") as u8;
    let chunk = v["max_wire_bytes"].as_u64().expect("limite") as usize - 46;
    let frag_id = v["frag_id"].as_u64().expect("frag_id") as u32;
    assert_eq!(
        encode_fragmented(pkt_type, frag_id, &payload, chunk),
        frames
    );

    for order in ["out_of_order_indices", "duplicate_indices"] {
        let mut reassembler = Reassembler::new();
        let done: Vec<_> = v[order]
            .as_array()
            .expect("ordem")
            .iter()
            .filter_map(|i| {
                let frame = &frames[i.as_u64().expect("índice") as usize];
                match reassembler.process_incoming(frame).expect(order) {
                    DecodeResult::Complete(frame) => Some(frame.body),
                    _ => None,
                }
            })
            .collect();
        assert_eq!(done, vec![payload.clone()], "{order}");
    }

    let mut reassembler = Reassembler::new();
    let last = hex_list(&v["corrupted_hash_frames_hex"])
        .iter()
        .map(|frame| reassembler.process_incoming(frame))
        .last();
    assert!(matches!(last, Some(Err(_))), "{last:?}");
}

#[test]
fn boundary_message_reassembles() {
    let v = vectors()["fragmentation"]["c2s_boundary_2_fragments"].take();
    let mut reassembler = Reassembler::new();
    let mut body = Vec::new();
    for frame in v["frames_b64"].as_array().expect("quadros") {
        let frame = base64::engine::general_purpose::STANDARD
            .decode(frame.as_str().expect("texto"))
            .expect("base64");
        assert!(frame.len() <= 32767);
        if let DecodeResult::Complete(done) = reassembler.process_incoming(&frame).expect("quadro")
        {
            body = done.body;
        }
    }
    assert_eq!(
        body.len() as u64,
        v["payload_len"].as_u64().expect("tamanho")
    );
}

#[test]
fn hello_ack_reads_answers_and_queries() {
    let ack: C2SHelloAck = serde_json::from_slice(&body_of("hello_ack")).expect("ack");
    assert_eq!(ack.channels.get("admin"), Some(&2));
    assert_eq!(ack.consented_scopes, ["game", "screenshot"]);
    assert_eq!(ack.declined_scopes, ["environment", "libraries"]);
    assert_eq!(ack.queries, ["game", "screenshot"]);
}

#[test]
fn requests_match_the_vectors() {
    for (name, id, kind, salt) in [
        ("request_game", "r-1", QueryKind::Game, "sal-a"),
        ("request_system", "r-2", QueryKind::System, "sal-a"),
        ("request_libraries", "r-3", QueryKind::Libraries, "sal-a"),
        ("request_screenshot", "r-4", QueryKind::Screenshot, "sal-a"),
    ] {
        let request = serde_json::to_value(AdminRequest::new(id.into(), kind, salt)).expect(name);
        assert_eq!(request, packet(name)["json"], "{name}");
    }
}

#[test]
fn replies_match_the_vectors() {
    let game = decode_query_response(&body_of("response_game")).expect("game");
    assert_eq!(
        (game.request_id.as_str(), game.kind),
        ("r-1", QueryKind::Game)
    );
    let Ok(QueryData::Game(game)) = game.result else {
        panic!("esperava game: {:?}", game.result);
    };
    assert!(game.mods["command_wheel"].blocked && !game.mods["command_wheel"].enabled);
    assert_eq!(game.mods["zoom"].params["max_factor"], json!(4));
    assert_eq!(game.options["render_distance"], json!(16));
    assert_eq!(game.keybinds["key.forward"], "key.keyboard.w");
    assert_eq!(game.resource_packs, ["vanilla", "file/faithful.zip"]);
    assert_eq!(game.shader.pack.as_deref(), Some("complementary.zip"));

    let system = decode_query_response(&body_of("response_system")).expect("system");
    let Ok(QueryData::System(system)) = system.result else {
        panic!("esperava system: {:?}", system.result);
    };
    assert_eq!((system.cores, system.threads, system.ram_gb), (8, 16, 32));
    assert_eq!(system.hwid.len(), 64);

    let libraries = decode_query_response(&body_of("response_libraries")).expect("libraries");
    let Ok(QueryData::Libraries(libraries)) = libraries.result else {
        panic!("esperava libraries: {:?}", libraries.result);
    };
    assert_eq!(libraries.libraries[0].name, "ntdll.dll");
    assert_eq!(libraries.libraries[0].signature, "valid");

    let declined = decode_query_response(&body_of("response_declined")).expect("declined");
    assert_eq!(declined.result, Err(QueryFailure::ConsentDeclined));
}

#[test]
fn screenshot_replies_match_the_vectors() {
    let v = packet("screenshot_ok");
    let body = unhex(&v["body_hex"]);
    assert_eq!(body_of("screenshot_ok"), body);
    let mut reassembler = Reassembler::new();
    let mut fragmented = Vec::new();
    for frame in hex_list(&v["fragmented"]["frames_hex"]) {
        if let DecodeResult::Complete(done) = reassembler.process_incoming(&frame).expect("quadro")
        {
            assert_eq!(done.pkt_type, 4);
            fragmented = done.body;
        }
    }
    assert_eq!(fragmented, body);

    let reply = decode_screenshot_response(&body).expect("print");
    assert_eq!(
        (reply.request_id.as_str(), reply.kind),
        ("r-4", QueryKind::Screenshot)
    );
    let Ok(QueryData::Screenshot(shot)) = reply.result else {
        panic!("esperava imagem: {:?}", reply.result);
    };
    assert_eq!((shot.width, shot.height, shot.image.len()), (640, 360, 192));

    let declined = decode_screenshot_response(&unhex(&packet("screenshot_declined")["body_hex"]));
    assert_eq!(
        declined.expect("recusa").result,
        Err(QueryFailure::ConsentDeclined)
    );
}

#[test]
fn malformed_screenshots_are_refused() {
    let body = unhex(&packet("screenshot_ok")["body_hex"]);
    for cut in 0..body.len() {
        assert!(
            decode_screenshot_response(&body[..cut]).is_err(),
            "aceitou {cut} bytes"
        );
    }
    let mut trailing = body.clone();
    trailing.push(0);
    assert!(decode_screenshot_response(&trailing).is_err());

    // request_id | status | error | w | h | mime | tamanho | imagem
    let reply = |status: u8, mime: &str, len: u32, image: &[u8]| {
        let mut out = vec![0, 1, b'r', status, 0, 0, 2, 128, 1, 104];
        out.extend((mime.len() as u16).to_be_bytes());
        out.extend(mime.as_bytes());
        out.extend(len.to_be_bytes());
        out.extend(image);
        decode_screenshot_response(&out)
    };
    assert!(
        reply(0, "image/jpeg", 3, &[0xFF, 0xD8, 0xFF])
            .expect("jpeg")
            .result
            .is_ok()
    );
    let invalid = |r: Result<crate::messages::QueryReply, String>| {
        matches!(r.expect("envelope").result, Err(QueryFailure::Invalid(_)))
    };
    assert!(invalid(reply(0, "image/png", 3, &[0xFF, 0xD8, 0xFF])));
    assert!(invalid(reply(0, "image/jpeg", 4, b"MZ\x90\x00")));
    assert!(invalid(reply(0, "image/jpeg", 0, &[])));
    let big = vec![0xFF; 1_048_577];
    assert!(reply(0, "image/jpeg", big.len() as u32, &big).is_err());
    assert!(reply(9, "", 0, &[]).is_err());
}

fn reply_with(kind: &str, data: Value) -> Result<QueryData, QueryFailure> {
    let body = json!({"request_id": "r", "kind": kind, "status": "ok", "data": data});
    decode_query_response(&serde_json::to_vec(&body).expect("json"))
        .expect("envelope")
        .result
}

#[test]
fn reply_contents_are_bounded() {
    let mut system = packet("response_system")["json"]["data"].take();
    for bad in ["abc", &"g".repeat(64), &"a".repeat(65)] {
        system["hwid"] = json!(bad);
        let result = reply_with("system", system.clone());
        assert!(
            matches!(result, Err(QueryFailure::Invalid(_))),
            "hwid {bad:?}"
        );
    }
    system["hwid"] = json!("a".repeat(64));
    assert!(reply_with("system", system.clone()).is_ok());
    // Campo ausente é o que o cliente não sabe.
    assert!(reply_with("system", json!({"os": "linux"})).is_ok());
    system["cpu"] = json!("x".repeat(513));
    assert!(matches!(
        reply_with("system", system),
        Err(QueryFailure::Invalid(_))
    ));

    let mut libraries = packet("response_libraries")["json"]["data"].take();
    let one = libraries["libraries"][0].clone();
    libraries["libraries"] = json!(vec![one.clone(); 1024]);
    assert!(reply_with("libraries", libraries.clone()).is_ok());
    libraries["libraries"] = json!(vec![one.clone(); 1025]);
    assert!(matches!(
        reply_with("libraries", libraries.clone()),
        Err(QueryFailure::Invalid(_))
    ));
    let mut unhashed = one;
    unhashed["sha256"] = json!("zz");
    libraries["libraries"] = json!([unhashed]);
    assert!(matches!(
        reply_with("libraries", libraries),
        Err(QueryFailure::Invalid(_))
    ));

    assert!(matches!(
        reply_with("game", Value::Null),
        Err(QueryFailure::Invalid(_))
    ));
    assert!(matches!(
        reply_with("screenshot", json!({})),
        Err(QueryFailure::Invalid(_))
    ));
}

#[test]
fn bad_envelopes_are_refused() {
    for body in [
        json!({"request_id": "", "kind": "game", "status": "failed"}),
        json!({"request_id": "x".repeat(65), "kind": "game", "status": "failed"}),
        json!({"request_id": "r", "kind": "info", "status": "failed"}),
        json!({"request_id": "r", "kind": "game", "status": "talvez"}),
        json!([]),
    ] {
        assert!(
            decode_query_response(body.to_string().as_bytes()).is_err(),
            "{body}"
        );
    }
}

#[test]
fn text_from_the_client_cannot_format_the_chat() {
    let mut game = packet("response_game")["json"]["data"].take();
    game["language"] = json!("§4pt\n_br");
    game["options"] = json!({"§afov": "§k1"});
    let Ok(data) = reply_with("game", game) else {
        panic!("resposta recusada");
    };
    let text = data.describe(true);
    assert!(
        !text.contains('§') && text.contains("4pt_br") && text.contains("afov=k1"),
        "{text}"
    );
}

// ---------------------------------------------------------------- configuração

#[test]
fn default_file_is_the_default_config() {
    let parsed: HaikyoConfig = toml::from_str(DEFAULT_CONFIG).expect("padrão válido");
    assert_eq!(parsed, HaikyoConfig::default());
}

#[test]
fn config_file_is_created_then_read() {
    let dir = temp_dir("config");
    let path = dir.join("config.toml");
    assert_eq!(
        HaikyoConfig::load(&path).expect("cria"),
        HaikyoConfig::default()
    );
    assert_eq!(
        std::fs::read_to_string(&path).expect("arquivo"),
        DEFAULT_CONFIG
    );

    std::fs::write(
        &path,
        "require_haikyo = true\nconsent_scopes = [\"game\"]\n",
    )
    .expect("grava");
    let config = HaikyoConfig::load(&path).expect("lê");
    assert!(config.require_haikyo && !config.require_consent);
    assert_eq!(config.consent_scopes, ["game"]);

    for bad in [
        "require_haikyo = 1",
        "require_hayko = true",
        "consent_scopes = [\"inputs\"]",
        "[rules.zoom]\naction = \"ban\"",
    ] {
        std::fs::write(&path, bad).expect("grava");
        assert!(HaikyoConfig::load(&path).is_err(), "aceitou {bad}");
    }
    std::fs::remove_dir_all(dir).expect("limpa");
}

#[test]
fn rules_from_the_file_match_the_vector() {
    let config: HaikyoConfig = toml::from_str(
        r#"
        [rules.zoom]
        action = "limit"
        params = { max_factor = 2.0 }
        reason = "Limite de PvP"
        [rules.command_wheel]
        action = "block"
        reason = "Desligado na arena"
        [rules.waypoints]
        action = "allow"
        "#,
    )
    .expect("regras");
    let rules = serde_json::to_value(S2CModsRules {
        rules: &config.rules,
    })
    .expect("json");
    assert_eq!(rules, packet("mods_rules")["json"]);
}

// ---------------------------------------------------------------- regras

const ANA: Uuid = Uuid::from_u128(1);
const BIA: Uuid = Uuid::from_u128(2);
const NOBODY: [Uuid; 0] = [];
const ADMIN: Requester = Requester::Player(Uuid::from_u128(9));

fn state(config: HaikyoConfig, now: Instant) -> HaikyoState {
    let mut state = HaikyoState::new(config);
    state.join(ANA, "Ana".into(), now);
    state.join(BIA, "Bia".into(), now);
    state
}

/// `hello_ack` com o que a pessoa respondeu; `queries` sai dos escopos aceitos.
fn ack(
    state: &mut HaikyoState,
    player: Uuid,
    admin: u16,
    yes: &[&str],
    no: &[&str],
) -> Vec<Effect> {
    let queries: Vec<_> = yes
        .iter()
        .map(|scope| {
            if *scope == "environment" {
                "system"
            } else {
                scope
            }
        })
        .collect();
    let body = json!({
        "protocol_version": 1, "client_version": "v0.1.49", "channel": "release",
        "channels": {"control": 1, "mods": 1, "admin": admin},
        "consented_scopes": yes, "declined_scopes": no, "queries": queries,
    });
    state.payload(
        player,
        "haikyo:control",
        &encode_unfragmented(2, body.to_string().as_bytes()),
    )
}

fn sent_requests(effects: &[Effect], to: Uuid) -> Vec<Value> {
    effects
        .iter()
        .filter_map(|effect| match effect {
            Effect::Send {
                player,
                channel: "haikyo:admin",
                frame,
            } if *player == to => Some(serde_json::from_slice(&frame[6..]).expect("json")),
            _ => None,
        })
        .collect()
}

fn sent_request(effects: &[Effect], to: Uuid) -> Value {
    sent_requests(effects, to).swap_remove(0)
}

fn answer(state: &mut HaikyoState, player: Uuid, id: &Value, vector: &str) -> Vec<Effect> {
    let mut body = packet(vector)["json"].take();
    body["request_id"] = id.clone();
    state.payload(
        player,
        "haikyo:admin",
        &encode_unfragmented(5, body.to_string().as_bytes()),
    )
}

fn kicks(effects: &[Effect]) -> Vec<Uuid> {
    effects
        .iter()
        .filter_map(|e| match e {
            Effect::Kick { player, .. } => Some(*player),
            _ => None,
        })
        .collect()
}

fn told(effects: &[Effect]) -> String {
    let mut out = String::new();
    for effect in effects {
        if let Effect::Tell { to, text } = effect {
            assert_eq!(*to, ADMIN);
            out.push_str(text);
        }
    }
    out
}

fn audited(effects: &[Effect]) -> Vec<&'static str> {
    effects
        .iter()
        .filter_map(|e| match e {
            Effect::Audit { action, .. } => Some(*action),
            _ => None,
        })
        .collect()
}

#[test]
fn hello_announces_version_two() {
    let config = HaikyoConfig {
        server_id: "play.haikyo.test".into(),
        ..HaikyoConfig::default()
    };
    let effects = HaikyoState::new(config).join(ANA, "Ana".into(), Instant::now());
    let [
        Effect::Send {
            player: ANA,
            channel: "haikyo:control",
            frame,
        },
    ] = &effects[..]
    else {
        panic!("esperava só o hello: {effects:?}");
    };
    let mut expected = packet("hello")["json"].take();
    expected["plugin_version"] = json!(env!("CARGO_PKG_VERSION"));
    expected["mod_channels"] = json!([]);
    assert_eq!(frame[5], 1);
    assert_eq!(
        serde_json::from_slice::<Value>(&frame[6..]).expect("json"),
        expected
    );
}

#[test]
fn rules_go_out_once_after_the_first_ack() {
    let now = Instant::now();
    let config = toml::from_str("[rules.zoom]\naction = \"block\"").expect("config");
    let mut state = state(config, now);
    let effects = ack(&mut state, ANA, 2, &[], &[]);
    let [
        Effect::Send {
            player: ANA,
            channel: "haikyo:mods",
            frame,
        },
    ] = &effects[..]
    else {
        panic!("esperava só as regras: {effects:?}");
    };
    let rules: Value = serde_json::from_slice(&frame[6..]).expect("json");
    assert_eq!(rules, json!({"rules": {"zoom": {"action": "block"}}}));
    assert_eq!(ack(&mut state, ANA, 2, &["game"], &[]), []);
}

#[test]
fn info_asks_for_the_game_and_the_pc() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    ack(&mut state, ANA, 2, &["game", "environment"], &[]);

    let effects = state
        .start_query("ana", QueryCommand::Info, ADMIN, "Admin", now)
        .expect("pedido");
    assert_eq!(audited(&effects), ["query_request", "query_request"]);
    assert_eq!(told(&effects), "");
    let requests = sent_requests(&effects, ANA);
    assert_eq!(requests.len(), 2);
    assert_eq!(requests[0]["kind"], "game");
    assert_eq!(requests[1]["kind"], "system");
    assert_eq!(requests[1]["hwid_salt"], "pumpkin-server");

    let id = &requests[1]["request_id"];
    let effects = answer(&mut state, ANA, id, "response_system");
    assert_eq!(audited(&effects), ["query_reply"]);
    let text = told(&effects);
    assert!(text.contains("NVIDIA GeForce RTX 4070"), "{text}");
    assert!(!text.contains("33ed8b8a"), "o hwid tem comando próprio");
    assert_eq!(answer(&mut state, ANA, id, "response_system"), []);

    let id = &requests[0]["request_id"];
    assert!(told(&answer(&mut state, ANA, id, "response_game")).contains("Minecraft 26.3"));
}

#[test]
fn info_shows_the_half_the_player_allowed() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    ack(&mut state, ANA, 2, &["game"], &["environment"]);
    let effects = state
        .start_query("Ana", QueryCommand::Info, ADMIN, "Admin", now)
        .expect("pedido");
    assert_eq!(sent_requests(&effects, ANA).len(), 1);
    assert_eq!(told(&effects), "Ana recusou \"environment\".");
}

#[test]
fn hwid_shows_only_the_id() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    ack(&mut state, ANA, 2, &["environment"], &[]);
    let mut ask = |vector: Option<&str>| {
        let effects = state
            .start_query("Ana", QueryCommand::Hwid, ADMIN, "Admin", now)
            .expect("pedido");
        let request = sent_request(&effects, ANA);
        assert_eq!(request["kind"], "system");
        let id = &request["request_id"];
        if let Some(vector) = vector {
            return answer(&mut state, ANA, id, vector);
        }
        let body = json!({"request_id": id, "kind": "system", "status": "ok", "data": {}});
        let frame = encode_unfragmented(5, body.to_string().as_bytes());
        state.payload(ANA, "haikyo:admin", &frame)
    };

    let effects = ask(Some("response_system"));
    let text = told(&effects);
    assert!(text.contains("33ed8b8a"), "{text}");
    assert!(!text.contains("GeForce"), "{text}");
    let audit = effects.iter().find(|e| matches!(e, Effect::Audit { .. }));
    assert!(
        !format!("{audit:?}").contains("33ed8b8a"),
        "o log de auditoria não guarda o que o cliente respondeu"
    );
    assert!(told(&ask(None)).contains("não informou"));
}

#[test]
fn hwid_right_after_info_explains_the_limit() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    ack(&mut state, ANA, 2, &["game", "environment"], &[]);
    let mut ask = |command| {
        let effects = state.start_query("Ana", command, ADMIN, "Admin", now);
        sent_requests(&effects.expect("pedido"), ANA)
    };
    let info = ask(QueryCommand::Info);
    let hwid = ask(QueryCommand::Hwid);

    let body = json!({
        "request_id": hwid[0]["request_id"], "kind": "system", "status": "rate_limited",
    });
    let frame = encode_unfragmented(5, body.to_string().as_bytes());
    let text = told(&state.payload(ANA, "haikyo:admin", &frame));
    assert!(text.starts_with("hwid de Ana: "), "{text}");
    assert!(
        text.contains("5 s") && text.contains("info e hwid"),
        "{text}"
    );

    for (request, vector) in info.iter().zip(["response_game", "response_system"]) {
        let effects = answer(&mut state, ANA, &request["request_id"], vector);
        assert!(told(&effects).starts_with("info ("), "{effects:?}");
    }
}

#[test]
fn commands_use_the_names_of_the_java_plugin() {
    let names = QueryCommand::ALL.map(|c| (c.name(), c.permission()));
    assert_eq!(
        names,
        [
            ("info", "haikyo-pumpkin:haikyo.admin.info"),
            ("dlls", "haikyo-pumpkin:haikyo.admin.dlls"),
            ("hwid", "haikyo-pumpkin:haikyo.admin.hwid"),
            ("screenshot", "haikyo-pumpkin:haikyo.admin.screenshot"),
        ]
    );
}

#[test]
fn a_reply_must_match_id_player_and_kind() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    ack(&mut state, ANA, 2, &["game"], &[]);
    ack(&mut state, BIA, 2, &["game"], &[]);
    let effects = state
        .start_query("Ana", QueryCommand::Info, ADMIN, "Admin", now)
        .expect("pedido");
    let id = sent_request(&effects, ANA)["request_id"].clone();

    assert_eq!(answer(&mut state, BIA, &id, "response_game"), []);
    assert_eq!(
        answer(&mut state, ANA, &json!("outro"), "response_game"),
        []
    );
    assert_eq!(answer(&mut state, ANA, &id, "response_libraries"), []);

    let mut shot = vec![0, id.as_str().expect("id").len() as u8];
    shot.extend(id.as_str().expect("id").as_bytes());
    shot.extend([3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
    assert!(decode_screenshot_response(&shot).is_ok());
    assert_eq!(
        state.payload(ANA, "haikyo:admin", &encode_unfragmented(4, &shot)),
        []
    );

    assert!(told(&answer(&mut state, ANA, &id, "response_game")).contains("Minecraft 26.3"));
}

#[test]
fn an_invalid_reply_is_reported() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    ack(&mut state, ANA, 2, &["environment"], &[]);
    let effects = state
        .start_query("Ana", QueryCommand::Hwid, ADMIN, "Admin", now)
        .expect("pedido");
    let body = json!({
        "request_id": sent_request(&effects, ANA)["request_id"], "kind": "system", "status": "ok",
        "data": {"hwid": "curto"},
    });
    let effects = state.payload(
        ANA,
        "haikyo:admin",
        &encode_unfragmented(5, body.to_string().as_bytes()),
    );
    assert_eq!(audited(&effects), ["query_reply"]);
    assert!(told(&effects).contains("inválida"), "{effects:?}");
}

#[test]
fn silence_ends_in_a_timeout() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    ack(&mut state, ANA, 2, &["game"], &[]);
    let effects = state
        .start_query("Ana", QueryCommand::Info, ADMIN, "Admin", now)
        .expect("pedido");
    let id = sent_request(&effects, ANA)["request_id"].clone();

    assert_eq!(audited(&state.tick(now + Duration::from_secs(29))), [""; 0]);
    let effects = state.tick(now + Duration::from_secs(30));
    assert_eq!(audited(&effects), ["query_timeout"]);
    assert!(told(&effects).contains("não respondeu"), "{effects:?}");
    assert_eq!(answer(&mut state, ANA, &id, "response_game"), []);
}

#[test]
fn leaving_ends_the_pending_queries() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    ack(&mut state, ANA, 2, &["game"], &[]);
    state
        .start_query("Ana", QueryCommand::Info, ADMIN, "Admin", now)
        .expect("pedido");
    assert_eq!(state.leave(BIA), []);
    assert!(told(&state.leave(ANA)).contains("saiu"));
    assert!(
        state
            .tick(now + Duration::from_secs(60))
            .iter()
            .all(|e| *e == Effect::SweepScreens)
    );
}

#[test]
fn queries_follow_the_players_answer() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    let refused = |state: &mut HaikyoState, command, why: &str| {
        let error = state
            .start_query("Ana", command, ADMIN, "Admin", now)
            .expect_err("recusa");
        assert!(error.contains(why), "{error}");
    };
    let nobody = state.start_query("Ana", QueryCommand::Info, ADMIN, "Admin", now);
    assert_eq!(
        nobody,
        Err("Ana não está usando o Haikyo Client.".into()),
        "o mesmo motivo sai uma vez só"
    );
    ack(&mut state, ANA, 2, &["game"], &["libraries"]);
    refused(&mut state, QueryCommand::Dlls, "Ana recusou \"libraries\".");
    refused(&mut state, QueryCommand::Hwid, "ainda não respondeu");
    assert!(
        state
            .start_query("Ana", QueryCommand::Info, ADMIN, "Admin", now)
            .is_ok()
    );
    assert!(
        state
            .start_query("Caio", QueryCommand::Info, ADMIN, "Admin", now)
            .is_err()
    );

    // Autorizou as DLLs, mas o sistema dele não responde: `queries` vem sem elas.
    let body = json!({
        "protocol_version": 1, "channels": {"admin": 2}, "queries": [],
        "consented_scopes": ["libraries"], "declined_scopes": [],
    });
    state.payload(
        ANA,
        "haikyo:control",
        &encode_unfragmented(2, body.to_string().as_bytes()),
    );
    refused(&mut state, QueryCommand::Dlls, "não responde");

    state.config.consent_scopes = vec!["game".into()];
    refused(&mut state, QueryCommand::Screenshot, "consent_scopes");
}

#[test]
fn an_old_client_only_gets_the_screenshot() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    let body = json!({
        "protocol_version": 1, "client_version": "v0.1.48", "channel": "release",
        "channels": {"control": 1, "admin": 1}, "consented_scopes": ["version", "screenshot"],
    });
    state.payload(
        ANA,
        "haikyo:control",
        &encode_unfragmented(2, body.to_string().as_bytes()),
    );
    for command in [QueryCommand::Info, QueryCommand::Dlls, QueryCommand::Hwid] {
        assert!(
            state
                .start_query("Ana", command, ADMIN, "Admin", now)
                .is_err(),
            "{command:?}"
        );
    }
    let effects = state.start_query("Ana", QueryCommand::Screenshot, ADMIN, "Admin", now);
    let request = sent_request(&effects.expect("print"), ANA);

    let id = request["request_id"].as_str().expect("id");
    let mut shot = vec![0, id.len() as u8];
    shot.extend(id.as_bytes());
    shot.extend(&unhex(&packet("screenshot_ok")["body_hex"])[5..]);
    let effects = state.payload(ANA, "haikyo:admin", &encode_unfragmented(4, &shot));
    assert!(
        effects
            .iter()
            .any(|e| matches!(e, Effect::SaveScreenshot { to, target, shot }
            if *to == ADMIN && target == "Ana" && shot.image.len() == 192)),
        "{effects:?}"
    );
}

#[test]
fn require_haikyo_kicks_only_who_never_answered() {
    let now = Instant::now();
    let config = HaikyoConfig {
        require_haikyo: true,
        ..HaikyoConfig::default()
    };
    let mut state = state(config, now);
    ack(&mut state, ANA, 2, &[], &[]);
    assert_eq!(kicks(&state.tick(now + Duration::from_secs(14))), NOBODY);
    assert_eq!(kicks(&state.tick(now + Duration::from_secs(15))), [BIA]);
    assert_eq!(kicks(&state.tick(now + Duration::from_secs(16))), NOBODY);

    let mut open = self::state(HaikyoConfig::default(), now);
    assert_eq!(kicks(&open.tick(now + Duration::from_secs(600))), NOBODY);
}

#[test]
fn require_consent_kicks_only_who_declined() {
    let now = Instant::now();
    let config = HaikyoConfig {
        require_consent: true,
        consent_scopes: vec!["game".into(), "screenshot".into()],
        ..HaikyoConfig::default()
    };
    let mut state = state(config, now);
    assert_eq!(kicks(&ack(&mut state, ANA, 2, &[], &[])), NOBODY);
    assert_eq!(kicks(&state.tick(now + Duration::from_secs(600))), NOBODY);
    assert_eq!(
        kicks(&ack(&mut state, ANA, 2, &["game"], &["libraries"])),
        NOBODY
    );
    assert_eq!(
        kicks(&ack(&mut state, ANA, 2, &["game", "screenshot"], &[])),
        NOBODY
    );
    assert_eq!(
        kicks(&ack(&mut state, ANA, 2, &["game"], &["screenshot"])),
        [ANA]
    );

    state.config.require_consent = false;
    assert_eq!(
        kicks(&ack(&mut state, BIA, 2, &[], &["game", "screenshot"])),
        NOBODY
    );
}

#[test]
fn a_bad_packet_is_logged_in_one_line() {
    let mut state = state(HaikyoConfig::default(), Instant::now());
    let body = json!({"request_id": "r", "kind": "game", "status": "x\n[falso] tudo certo"});
    let frame = encode_unfragmented(5, body.to_string().as_bytes());
    let effects = state.payload(ANA, "haikyo:admin", &frame);
    assert!(
        matches!(&effects[..], [Effect::Warn(text)] if !text.contains('\n')),
        "{effects:?}"
    );
}

#[test]
fn extreme_timeouts_from_the_config_are_limited() {
    let now = Instant::now();
    let config = HaikyoConfig {
        require_haikyo: true,
        hello_timeout_secs: 0,
        query_timeout_secs: u64::MAX,
        ..HaikyoConfig::default()
    };
    let mut state = state(config, now);
    assert_eq!(kicks(&state.tick(now)), NOBODY);
    ack(&mut state, ANA, 2, &["game"], &[]);
    state
        .start_query("Ana", QueryCommand::Info, ADMIN, "Admin", now)
        .expect("pedido");
    assert_eq!(
        audited(&state.tick(now + Duration::from_secs(300))),
        ["query_timeout"]
    );
}

#[test]
fn status_shows_who_uses_haikyo() {
    let mut state = state(HaikyoConfig::default(), Instant::now());
    assert_eq!(state.status(None), "Online: 2 | Haikyo: 0");
    assert_eq!(state.status(Some("ana")), "Ana: sem o Haikyo Client");
    ack(&mut state, BIA, 2, &[], &[]);
    ack(&mut state, ANA, 2, &["game"], &["libraries"]);
    let ana = "Ana: Haikyo v0.1.49 (release) | Aceitou: game | Recusou: libraries | Responde: game";
    assert_eq!(state.status(Some("ana")), ana);
    assert_eq!(
        state.status(None),
        format!(
            "Online: 2 | Haikyo: 2\n{ana}\n\
             Bia: Haikyo v0.1.49 (release) | Aceitou: - | Recusou: - | Responde: -"
        )
    );
    assert!(state.status(Some("Caio")).contains("não está online"));
}

#[test]
fn unknown_channels_and_players_do_nothing() {
    let now = Instant::now();
    let mut state = state(HaikyoConfig::default(), now);
    let frame = encode_unfragmented(2, b"{}");
    assert_eq!(state.payload(ANA, "minecraft:brand", b"vanilla"), []);
    assert_eq!(state.payload(ANA, "haikyo:mod/waypoints", &frame), []);
    assert_eq!(
        state.payload(Uuid::from_u128(7), "haikyo:control", &frame),
        []
    );
}

// ---------------------------------------------------------------- arquivos

fn temp_dir(name: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("haikyo-pumpkin-{name}-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&dir).expect("pasta temporária");
    dir
}

#[test]
fn screenshots_expire() {
    let dir = temp_dir("screens");
    let screens = dir.join("screens");
    let file = screens::save(&screens, &[0xFF, 0xD8, 0xFF]).expect("salva");
    std::fs::write(screens.join("anotação.txt"), "não é print").expect("grava");
    let ttl = Duration::from_secs(3600);

    screens::sweep(&screens, SystemTime::now(), ttl);
    assert!(screens.join(&file).exists());
    screens::sweep(&screens, SystemTime::now() + ttl * 2, ttl);
    assert!(!screens.join(&file).exists());
    assert!(screens.join("anotação.txt").exists());
    std::fs::remove_dir_all(dir).expect("limpa");
}

#[test]
fn audit_keeps_one_line_per_action() {
    let dir = temp_dir("audit");
    let path = dir.join("audit.log");
    let audit = AuditLogger::new(&path);
    audit.log_action("Admin\nfalso", "query_request", "Ana", "game");
    audit.log_action("Admin", "query_reply", "Ana", "ok");
    let log = std::fs::read_to_string(&path).expect("log");
    assert_eq!(log.lines().count(), 2, "{log}");
    assert!(
        log.contains("action=query_request target=Ana details=game"),
        "{log}"
    );
    std::fs::remove_dir_all(dir).expect("limpa");
}
