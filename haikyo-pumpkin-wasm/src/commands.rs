use std::sync::Arc;
use std::time::Instant;

use pumpkin_plugin_api::{
    Server,
    command::{
        Arg, ArgumentType, Command, CommandError, CommandNode, CommandSender, ConsumedArgs,
        StringType,
    },
    commands::CommandHandler,
    wit::pumpkin::plugin::text::TextComponent,
};

use crate::state::{QueryCommand, Requester};
use crate::{Shared, from_wit};

/// Exigida pelo `/haikyo` inteiro; cada subcomando pede também a sua.
pub const PERMISSION: &str = "haikyo-pumpkin:haikyo.admin";
pub const STATUS_PERMISSION: &str = "haikyo-pumpkin:haikyo.command.status";
const NO_PERMISSION: &str = "§cVocê não tem permissão para este comando.";

fn say(sender: &CommandSender, text: &str) {
    sender.send_message(TextComponent::text(&format!("§6[Haikyo]§r {text}")));
}

fn target_name(args: &ConsumedArgs) -> Option<String> {
    match args.get_value("target") {
        Arg::Simple(s) | Arg::Msg(s) => Some(s),
        _ => None,
    }
}

struct HaikyoUsageExecutor;

impl CommandHandler for HaikyoUsageExecutor {
    fn handle(
        &self,
        sender: CommandSender,
        _: Server,
        _: ConsumedArgs,
    ) -> Result<i32, CommandError> {
        say(
            &sender,
            "Uso: /haikyo status [jogador] | /haikyo <info|dlls|hwid|screenshot> <jogador>",
        );
        Ok(1)
    }
}

struct HaikyoStatusExecutor {
    shared: Arc<Shared>,
    with_target: bool,
}

impl CommandHandler for HaikyoStatusExecutor {
    fn handle(
        &self,
        sender: CommandSender,
        server: Server,
        args: ConsumedArgs,
    ) -> Result<i32, CommandError> {
        if !sender.has_permission(&server, STATUS_PERMISSION) {
            say(&sender, NO_PERMISSION);
            return Ok(0);
        }
        let target = self.with_target.then(|| target_name(&args)).flatten();
        let text = self.shared.state().status(target.as_deref());
        say(&sender, &text);
        Ok(1)
    }
}

struct HaikyoQueryExecutor {
    shared: Arc<Shared>,
    command: QueryCommand,
}

impl CommandHandler for HaikyoQueryExecutor {
    fn handle(
        &self,
        sender: CommandSender,
        server: Server,
        args: ConsumedArgs,
    ) -> Result<i32, CommandError> {
        if !sender.has_permission(&server, self.command.permission()) {
            say(&sender, NO_PERMISSION);
            return Ok(0);
        }
        let Some(target) = target_name(&args) else {
            say(&sender, "§cJogador alvo não especificado.");
            return Ok(0);
        };
        let to = sender.as_player().map_or(Requester::Console, |player| {
            Requester::Player(from_wit(player.get_id()))
        });
        let result = self.shared.state().start_query(
            &target,
            self.command,
            to,
            &sender.get_name(),
            Instant::now(),
        );
        match result {
            Ok(effects) => {
                self.shared.apply(&server, effects);
                say(
                    &sender,
                    &format!("Consulta {} enviada para {target}.", self.command.name()),
                );
                Ok(1)
            }
            Err(why) => {
                say(&sender, &format!("§c{why}"));
                Ok(0)
            }
        }
    }
}

pub fn build_haikyo_command(shared: &Arc<Shared>) -> Command {
    let target = || CommandNode::argument("target", &ArgumentType::String(StringType::SingleWord));
    let status = |with_target| HaikyoStatusExecutor {
        shared: Arc::clone(shared),
        with_target,
    };
    let mut root = Command::new(
        &["haikyo".to_string()],
        "Comandos de administração e consulta do Haikyo Client",
    )
    .execute(HaikyoUsageExecutor)
    .then(
        CommandNode::literal("status")
            .execute(status(false))
            .then(target().execute(status(true))),
    );
    for command in QueryCommand::ALL {
        let query = HaikyoQueryExecutor {
            shared: Arc::clone(shared),
            command,
        };
        root = root.then(CommandNode::literal(command.name()).then(target().execute(query)));
    }
    root
}
