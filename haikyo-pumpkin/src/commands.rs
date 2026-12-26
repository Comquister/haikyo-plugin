use std::sync::Arc;
use std::time::Instant;

use pumpkin_core::command::argument_builder::{ArgumentBuilder, argument, command, literal};
use pumpkin_core::command::argument_types::core::string::StringArgumentType;
use pumpkin_core::command::context::command_context::CommandContext;
use pumpkin_core::command::node::detached::CommandDetachedNode;
use pumpkin_core::command::node::{CommandExecutor, CommandExecutorResult};
use pumpkin_util::permission::{Permission, PermissionDefault, PermissionLvl};
use pumpkin_util::text::TextComponent;

use crate::Shared;
use crate::state::{QueryCommand, Requester};

/// Exigida pelo `/haikyo` inteiro; cada subcomando pede também a sua.
pub const PERMISSION: &str = "haikyo-pumpkin:haikyo.admin";
pub const STATUS_PERMISSION: &str = "haikyo-pumpkin:haikyo.command.status";
const NO_PERMISSION: &str = "§cVocê não tem permissão para este comando.";

/// Quem recebe `haikyo.admin` leva tudo: as consultas pelo prefixo do nome, o status como filho.
pub fn permissions() -> Vec<Permission> {
    let op = || PermissionDefault::Op(PermissionLvl::Two);
    let mut admin = Permission::new(PERMISSION, "Permite usar o comando /haikyo", op());
    admin.add_child(STATUS_PERMISSION, true);
    let mut all = vec![
        admin,
        Permission::new(STATUS_PERMISSION, "Permite usar /haikyo status", op()),
    ];
    all.extend(QueryCommand::ALL.map(|command| {
        let description = format!("Permite usar /haikyo {}", command.name());
        Permission::new(command.permission(), &description, op())
    }));
    all
}

fn say(context: &CommandContext, text: &str) {
    context
        .source
        .send_message(TextComponent::text(format!("§6[Haikyo]§r {text}")));
}

struct HaikyoUsageExecutor;

impl CommandExecutor for HaikyoUsageExecutor {
    fn execute(&self, context: &CommandContext) -> CommandExecutorResult {
        say(
            context,
            "Uso: /haikyo status [jogador] | /haikyo <info|dlls|hwid|screenshot> <jogador>",
        );
        Ok(1)
    }
}

struct HaikyoStatusExecutor {
    shared: Arc<Shared>,
}

impl CommandExecutor for HaikyoStatusExecutor {
    fn execute(&self, context: &CommandContext) -> CommandExecutorResult {
        if !context.source.has_permission(STATUS_PERMISSION) {
            say(context, NO_PERMISSION);
            return Ok(0);
        }
        let target = StringArgumentType::get(context, "target").ok();
        let text = self.shared.state().status(target);
        say(context, &text);
        Ok(1)
    }
}

struct HaikyoQueryExecutor {
    shared: Arc<Shared>,
    command: QueryCommand,
}

impl CommandExecutor for HaikyoQueryExecutor {
    fn execute(&self, context: &CommandContext) -> CommandExecutorResult {
        if !context.source.has_permission(self.command.permission()) {
            say(context, NO_PERMISSION);
            return Ok(0);
        }
        let target = StringArgumentType::get(context, "target")?;
        let to = context
            .source
            .as_player()
            .map_or(Requester::Console, |player| {
                Requester::Player(player.gameprofile.id)
            });
        let result = self.shared.state().start_query(
            target,
            self.command,
            to,
            &context.source.name,
            Instant::now(),
        );
        match result {
            Ok(effects) => {
                self.shared.apply(context.source.server(), effects);
                say(
                    context,
                    &format!("Consulta {} enviada para {target}.", self.command.name()),
                );
                Ok(1)
            }
            Err(why) => {
                say(context, &format!("§c{why}"));
                Ok(0)
            }
        }
    }
}

pub fn build_haikyo_command(shared: &Arc<Shared>) -> CommandDetachedNode {
    let target = || argument("target", StringArgumentType::SingleWord);
    let status = || HaikyoStatusExecutor {
        shared: Arc::clone(shared),
    };
    let mut root = command(
        "haikyo",
        "Comandos de administração e consulta do Haikyo Client",
    )
    .executes(HaikyoUsageExecutor)
    .then(
        literal("status")
            .executes(status())
            .then(target().executes(status())),
    );
    for command in QueryCommand::ALL {
        let query = HaikyoQueryExecutor {
            shared: Arc::clone(shared),
            command,
        };
        root = root.then(literal(command.name()).then(target().executes(query)));
    }
    root.into()
}

#[cfg(test)]
mod permission_tests {
    use pumpkin_util::permission::PermissionManager;
    use uuid::Uuid;

    use super::*;

    #[test]
    fn admin_grants_everything_except_what_is_denied() {
        let manager = PermissionManager::new();
        for permission in permissions() {
            manager.register_permission(permission).expect("registro");
        }
        let nodes = || {
            QueryCommand::ALL
                .map(QueryCommand::permission)
                .into_iter()
                .chain([PERMISSION, STATUS_PERMISSION])
        };
        let staff = Uuid::from_u128(1);
        let has = |node: &str, level| manager.has_permission(&staff, node, level);
        for node in nodes() {
            assert!(!has(node, PermissionLvl::Zero), "{node}");
            assert!(has(node, PermissionLvl::Two), "{node}");
        }

        manager.set_permission(staff, PERMISSION, true);
        for node in nodes() {
            assert!(has(node, PermissionLvl::Zero), "{node}");
        }
        for node in [STATUS_PERMISSION, QueryCommand::Hwid.permission()] {
            manager.set_permission(staff, node, false);
            assert!(!has(node, PermissionLvl::Four), "{node}");
        }
        assert!(has(QueryCommand::Info.permission(), PermissionLvl::Zero));
    }
}
