package xuanmo.aubade.core.command;

import java.util.List;
import java.util.Locale;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import xuanmo.arcartxsuite.api.aubade.command.CompositeCommand;
import xuanmo.arcartxsuite.api.aubade.permission.Permission;
import xuanmo.aubade.core.AubadeCore;

public class IslandCreateCommand extends CompositeCommand {
  private final AubadeCore core;

  public IslandCreateCommand(AubadeCore core) {
    super("create", "创建空岛", Permission.PLAYER_CREATE, true);
    this.core = core;
  }

  @Override
  public boolean execute(CommandSender sender, String[] args) {
    if (!checkPlayer(sender) || !checkPermission(sender)) return false;
    Player player = (Player) sender;
    if (args.length == 0 && core.homes().choose(player, 0)) return true;
    core.homes().createAndEnter(player, args.length == 0 ? "default" : String.join(" ", args));
    return true;
  }

  @Override
  public List<String> tabComplete(CommandSender sender, String[] args) {
    if (!checkPermission(sender) || args.length != 1 || core.homes() == null) return List.of();
    String prefix = args[0].toLowerCase(Locale.ROOT);
    return core.homes().blueprintIds().stream()
        .filter(id -> id.toLowerCase(Locale.ROOT).startsWith(prefix))
        .toList();
  }
}
