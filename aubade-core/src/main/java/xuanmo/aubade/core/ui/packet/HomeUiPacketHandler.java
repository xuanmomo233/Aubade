package xuanmo.aubade.core.ui.packet;

import java.util.*;
import org.bukkit.entity.Player;
import xuanmo.aubade.core.AubadeCore;

public final class HomeUiPacketHandler extends BasePacketHandler {
  public HomeUiPacketHandler(AubadeCore core) {
    super(core);
  }

  @Override
  public boolean canHandle(String id) {
    return Set.of("AUBADE_HOME", "AUBADE_HOME_LIST", "AUBADE_HOME_VISIT").contains(id);
  }

  @Override
  protected void doHandle(Player player, String id, List<String> data) {
    if (core.stopping() || core.homes() == null || !player.hasPermission("aubade.player")) return;
    if (data.size() > 5 || data.stream().anyMatch(value -> value == null || value.length() > 128))
      return;
    try {
      if ("AUBADE_HOME_LIST".equals(id)) {
        core.homes().list(player, data.isEmpty() ? 0 : Integer.parseInt(data.getFirst()));
        return;
      }
      if ("AUBADE_HOME_VISIT".equals(id)) {
        if (!data.isEmpty()) core.homes().visitById(player, UUID.fromString(data.getFirst()));
        return;
      }
      if (data.isEmpty()) return;
      String action = data.getFirst();
      switch (action) {
        case "choose" ->
            core.homes().choose(player, data.size() > 1 ? Integer.parseInt(data.get(1)) : 0);
        case "panel" -> core.homes().panel(player);
        case "create" -> {
          if (data.size() == 2) core.homes().createAndEnter(player, data.get(1));
        }
        case "home",
                "sethome",
                "public",
                "private",
                "upgrade",
                "members",
                "role",
                "kick",
                "invite",
                "accept",
                "deny" ->
            core.getCommandManager().executeRoot(player, "aubade", data.toArray(String[]::new));
        default -> {}
      }
    } catch (IllegalArgumentException e) {
      player.sendMessage("§c无效家园操作: " + e.getMessage());
    }
  }
}
