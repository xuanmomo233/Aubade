package xuanmo.aubade.game.skyblock.command;

import java.util.List;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import xuanmo.arcartxsuite.api.aubade.command.CompositeCommand;
import xuanmo.aubade.game.skyblock.SkyBlockAddon;

public class SkyBlockCommand extends CompositeCommand {

  public SkyBlockCommand(SkyBlockAddon addon) {
    super("skyblock", "skyblock info", "aubade.player.skyblock", true);
  }

  @Override
  public boolean execute(CommandSender sender, String[] args) {
    if (!checkPlayer(sender) || !checkPermission(sender)) {
      return false;
    }
    Player player = (Player) sender;
    player.sendMessage("§a空岛家园按需加载，使用 /aubade help 查看命令。");
    return true;
  }

  @Override
  public List<String> tabComplete(CommandSender sender, String[] args) {
    return List.of();
  }
}
