package xuanmo.aubade.core.command;

import java.util.List;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import xuanmo.arcartxsuite.api.aubade.command.CompositeCommand;
import xuanmo.arcartxsuite.api.aubade.permission.Permission;
import xuanmo.aubade.core.AubadeCore;

/** /aubade 根命令的默认 help 处理器。 */
public final class AubadePlayerCommand extends CompositeCommand {

  private final AubadeCore core;

  public AubadePlayerCommand(AubadeCore core) {
    super("help", "显示岛屿命令帮助", Permission.PLAYER, false);
    this.core = core;
  }

  @Override
  public boolean execute(CommandSender sender, String[] args) {
    if (sender instanceof Player player
        && core.getUiManager() != null
        && core.getUiManager().openUi(player, "aubade_main")) {
      return true;
    }
    sender.sendMessage("§6========== §e晨曲 岛屿帮助 §6==========");
    sender.sendMessage("§e/aubade create [蓝图] §7— 创建新岛屿");
    sender.sendMessage("§e/aubade delete §7— 删除当前岛屿");
    sender.sendMessage("§e/aubade home §7— 传送到岛屿出生点");
    sender.sendMessage("§e/aubade sethome §7— 设置岛屿出生点");
    sender.sendMessage("§e/aubade invite <玩家> §7— 邀请玩家加入");
    sender.sendMessage("§e/aubade accept §7— 接受邀请");
    sender.sendMessage("§e/aubade kick <玩家> §7— 踢出成员");
    sender.sendMessage("§e/aubade leave §7— 离开当前岛屿");
    sender.sendMessage("§e/aubade info §7— 查看空岛信息");
    sender.sendMessage("§e/aubade upgrade §7— 扩建空岛");
    sender.sendMessage("§e/aubade list §7— 浏览公开空岛");
    sender.sendMessage("§6=======================================");
    return true;
  }

  @Override
  public List<String> tabComplete(CommandSender sender, String[] args) {
    return List.of();
  }
}
