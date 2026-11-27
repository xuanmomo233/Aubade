package xuanmo.aubade.core.command;

import java.util.*;
import java.util.function.*;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import xuanmo.arcartxsuite.api.aubade.command.*;
import xuanmo.arcartxsuite.api.aubade.island.*;
import xuanmo.aubade.core.AubadeCore;
import xuanmo.aubade.core.home.HomeService;

/** Commands and UI delegate to the same validated actions. */
public final class AubadeHomeCommands {
  private final AubadeCore core;

  public AubadeHomeCommands(AubadeCore core) {
    this.core = core;
  }

  public void registerHomeActions(CommandManager manager) {
    bind(manager, "public", (p, a) -> managed(p, i -> core.homes().visibility(p, i, true)));
    bind(manager, "private", (p, a) -> managed(p, i -> core.homes().visibility(p, i, false)));
    bind(
        manager,
        "list",
        (p, a) -> core.homes().list(p, a.length == 0 ? 0 : Integer.parseInt(a[0]) - 1));
    bind(
        manager,
        "templates",
        (p, a) -> p.sendMessage("§a家园模板: §f" + String.join(", ", core.homes().templates().list())));
    bind(manager, "sethome", (p, a) -> managed(p, i -> core.homes().setSpawn(p, i)));
    bind(manager, "setspawn", (p, a) -> managed(p, i -> core.homes().setSpawn(p, i)));
    bind(manager, "gui", (p, a) -> core.homes().panel(p));
    bind(manager, "upgrade", (p, a) -> managed(p, i -> core.homes().upgrade(p, i)));
    bind(
        manager,
        "members",
        (p, a) ->
            managed(
                p,
                i -> core.homes().members(p, i, a.length == 0 ? 0 : Integer.parseInt(a[0]) - 1)));
    bind(manager, "role", (p, a) -> changeRole(p, a));
    bind(
        manager,
        "invite",
        (p, a) -> {
          if (a.length == 0) {
            p.sendMessage("§e/aubade invite <在线玩家>");
            return;
          }
          Player target = core.getServer().getPlayerExact(a[0]);
          if (target == null) {
            p.sendMessage("§c目标玩家不在线。");
            return;
          }
          managed(
              p,
              i -> {
                if (HomeService.canManage(i, p.getUniqueId()))
                  core.getIslandManager().invitePlayer(i, target, p.getUniqueId());
              });
        });
    bind(
        manager,
        "deny",
        (p, a) -> {
          core.getIslandManager().rejectInvite(p.getUniqueId());
          p.sendMessage("§e已拒绝邀请。");
        });
    bind(
        manager,
        "kick",
        (p, a) -> {
          if (a.length < 1) throw new IllegalArgumentException("用法: kick <玩家或 UUID>");
          UUID target = playerId(a[0]);
          managed(
              p,
              i -> {
                requireManage(p, i, target);
                i.getMembers().remove(target);
                i.getTrustedPlayers().remove(target);
                core.homes()
                    .save(
                        i,
                        p,
                        () -> {
                          core.homes().evictDenied(i);
                          core.homes().members(p, i);
                        },
                        () -> {});
              });
        });
    for (boolean ban : List.of(true, false))
      bind(
          manager,
          ban ? "ban" : "unban",
          (p, a) -> {
            if (a.length < 1) throw new IllegalArgumentException("用法: ban/unban <玩家或 UUID>");
            UUID target = playerId(a[0]);
            managed(
                p,
                i -> {
                  requireManage(p, i, target);
                  if (ban) i.getBannedPlayers().add(target);
                  else i.getBannedPlayers().remove(target);
                  core.homes()
                      .save(
                          i,
                          p,
                          () -> {
                            core.homes().evictDenied(i);
                            p.sendMessage(ban ? "§a已封禁该玩家。" : "§a已解除封禁。");
                          },
                          () -> {});
                });
          });
    bind(
        manager,
        "visit",
        (p, a) -> {
          if (a.length == 0) {
            core.homes().list(p, 0);
            return;
          }
          core.homes().lookupOwner(p, playerId(a[0]), i -> core.homes().go(p, i, false));
        });
    manager.registerSubCommand(
        "isadmin",
        new Action(
            "pool",
            true,
            (sender, args) -> {
              if (args.length == 2 && "unload".equals(args[0]))
                sender.sendMessage(
                    core.homes().pool().unload(Integer.parseInt(args[1]), false)
                        ? "§a已开始卸载归档。"
                        : "§e世界未加载或仍有玩家。");
              else sender.sendMessage("§a家园池已加载世界: " + core.homes().pool().loadedCount());
            }));
  }

  private void managed(Player player, Consumer<Island> action) {
    var current = core.getIslandManager().getIslandAt(player.getLocation());
    if (current.isPresent() && current.get().getMembers().containsKey(player.getUniqueId()))
      core.homes().lookupId(player, current.get().getUniqueId(), action);
    else core.homes().lookupOwner(player, player.getUniqueId(), action);
  }

  public UUID playerId(String value) {
    try {
      return UUID.fromString(value);
    } catch (IllegalArgumentException ignored) {
    }
    var online = core.getServer().getPlayerExact(value);
    if (online != null) return online.getUniqueId();
    var cached = core.getServer().getOfflinePlayerIfCached(value);
    if (cached == null) throw new IllegalArgumentException("未知玩家，请填写其 UUID");
    return cached.getUniqueId();
  }

  private void requireManage(Player player, Island island, UUID target) {
    if (!HomeService.canManage(island, player.getUniqueId()) || target.equals(island.getOwner()))
      throw new IllegalArgumentException("无权修改该玩家");
    var member = island.getMembers().get(target);
    if (!player.getUniqueId().equals(island.getOwner())
        && member != null
        && member.getRole() == Role.SUB_OWNER) throw new IllegalArgumentException("只有主人可以管理副岛主");
  }

  private void changeRole(Player player, String[] args) {
    if (args.length != 2)
      throw new IllegalArgumentException("用法: role <玩家或 UUID> <member|operator>");
    UUID target = playerId(args[0]);
    Role role =
        switch (args[1].toLowerCase(Locale.ROOT)) {
          case "member" -> Role.MEMBER;
          case "operator", "sub_owner" -> Role.SUB_OWNER;
          default -> throw new IllegalArgumentException("角色只允许 member 或 operator");
        };
    managed(
        player,
        island -> {
          if (!player.getUniqueId().equals(island.getOwner())
              || target.equals(island.getOwner())
              || !island.getMembers().containsKey(target))
            throw new IllegalArgumentException("只有主人可以调整现有成员角色");
          island.getMembers().get(target).setRole(role);
          core.homes().save(island, player, () -> core.homes().members(player, island), () -> {});
        });
  }

  private void bind(CommandManager manager, String label, BiConsumer<Player, String[]> action) {
    manager.registerSubCommand(
        "island", new Action(label, false, (sender, args) -> action.accept((Player) sender, args)));
  }

  private final class Action extends CompositeCommand {
    private final boolean admin;
    private final BiConsumer<CommandSender, String[]> action;

    Action(String label, boolean admin, BiConsumer<CommandSender, String[]> action) {
      super(label, "家园 " + label, admin ? "aubade.admin" : "aubade.player", !admin);
      this.admin = admin;
      this.action = action;
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
      if (!checkPermission(sender) || !admin && !checkPlayer(sender)) return false;
      if (core.stopping()) {
        sender.sendMessage("§e模块正在关闭。");
        return true;
      }
      try {
        action.accept(sender, args);
      } catch (IllegalArgumentException e) {
        sender.sendMessage("§c" + e.getMessage());
      }
      return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
      return List.of();
    }
  }
}
