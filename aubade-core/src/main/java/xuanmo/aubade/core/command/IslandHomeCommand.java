package xuanmo.aubade.core.command;

import java.util.List;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import xuanmo.arcartxsuite.api.aubade.command.CompositeCommand;
import xuanmo.arcartxsuite.api.aubade.permission.Permission;
import xuanmo.aubade.core.AubadeCore;

/** /aubade home — 传送到岛屿出生点。 */
public class IslandHomeCommand extends CompositeCommand {

  private final AubadeCore core;

  public IslandHomeCommand(AubadeCore core) {
    super("home", "返回岛屿出生点", Permission.PLAYER, true);
    this.core = core;
  }

  @Override
  public boolean execute(CommandSender sender, String[] args) {
    if (!checkPlayer(sender) || !checkPermission(sender)) return false;
    Player player = (Player) sender;
    core.homes()
        .lookupOwner(
            player, player.getUniqueId(), island -> core.homes().go(player, island, false));
    return true;
  }

  @Override
  public List<String> tabComplete(CommandSender sender, String[] args) {
    return List.of();
  }
}
