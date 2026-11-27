package xuanmo.aubade.core;

import java.io.File;
import java.util.List;
import java.util.Objects;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import xuanmo.arcartxsuite.api.aubade.island.Island;
import xuanmo.arcartxsuite.api.aubade.island.IslandPermission;
import xuanmo.aubade.api.IslandAccess;
import xuanmo.aubade.core.command.AubadeCommandRouter;
import xuanmo.aubade.core.config.CoreConfig;
import xuanmo.aubade.core.integration.AubadePlaceholderExpansion;
import xuanmo.aubade.core.integration.StandaloneAx;
import xuanmo.aubade.core.integration.VaultCurrency;
import xuanmo.aubade.core.lifecycle.CoreLifecycleManager;
import xuanmo.aubade.core.ui.packet.AdminUiPacketDispatcher;

public final class AubadePlugin extends JavaPlugin {
    static final List<String> CORE_UI_FILES = List.of(
        "aubade_main.yml", "aubade_admin.yml", "aubade_create.yml", "aubade_invite.yml", "team_settings.yml",
        "warp_board.yml", "island_rename.yml", "team_transfer.yml", "warp_create.yml", "home_panel.yml",
        "home_list.yml", "home_members.yml");
    private AubadeCore core;
    private StandaloneAx ax;
    private Runnable removePlaceholder;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!new File(getDataFolder(), "messages.yml").isFile()) saveResource("messages.yml", false);
        var config = new CoreConfig(new File(getDataFolder(), "config.yml"), getLogger());
        config.load();
        validateStandalone(config);
        if (getServer().getPluginManager().isPluginEnabled("ArcartX")) ax = new StandaloneAx(this);
        var economy = getServer().getPluginManager().isPluginEnabled("Vault") ? new VaultCurrency(this) : null;
        core = new AubadeCore(this, getDataFolder(), getClass().getClassLoader(), ax, economy, ax, null);
        AubadeCore.set(core);
        core.coreConfig(config);
        var commands = new AubadeCommandRouter(core);
        core.commandManager(commands);
        core.lifecycleManager(new CoreLifecycleManager(core));
        core.lifecycleManager().onEnable();
        var command = Objects.requireNonNull(getCommand("aubade"));
        command.setExecutor((sender, ignored, label, args) -> commands.executeRoot(sender, label, args));
        command.setTabCompleter((sender, ignored, label, args) -> commands.completeRoot(sender, args));
        if (ax != null) {
            ax.dispatcher(new AdminUiPacketDispatcher(core));
            for (String file : CORE_UI_FILES) {
                String path = "arcartx/ui/" + file;
                if (!new File(getDataFolder(), path).isFile()) saveResource(path, false);
                String name = file.substring(0, file.length() - 4);
                String id = name.startsWith("home_") ? "aubade_" + name : name;
                core.uiManager().registerUi(id, id, new File(getDataFolder(), path));
            }
        }
        getServer().getServicesManager().register(IslandAccess.class, new IslandAccess() {
            @Override
            public java.util.Optional<java.util.UUID> islandAt(org.bukkit.Location location) {
                return core.islandManager().getIslandAt(location).map(Island::getUniqueId);
            }

            @Override
            public boolean mayOperate(java.util.UUID player, org.bukkit.Location location) {
                return core.islandManager().getIslandAt(location)
                    .map(island -> !island.getBannedPlayers().contains(player)
                            && island.hasPermission(player, IslandPermission.INTERACT)
                            && island.hasPermission(player, IslandPermission.USE_CONTAINER))
                    .orElse(false);
            }

            @Override
            public java.util.Optional<Mount> mountedAt(org.bukkit.Location location) {
                return core.islandManager().getIslandAt(location).flatMap(island ->
                    core.homes().pool().mountedOrigin(island.getUniqueId(), island.getProtectionRange())
                        .map(origin -> new Mount(island.getUniqueId(), island.getOwner(), origin.getWorld(),
                            origin.getBlockX(), origin.getBlockY(), origin.getBlockZ(), island.getProtectionRange())))
                    .filter(mount -> mount.contains(location));
            }
        }, this, ServicePriority.Normal);
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) registerPlaceholder();
    }

    private void registerPlaceholder() {
        var expansion = new AubadePlaceholderExpansion(core);
        if (expansion.register()) removePlaceholder = expansion::unregister;
    }

    public static void validateStandalone(CoreConfig config) {
        var raw = config.getRaw();
        if (raw.getBoolean("storage.shared") || config.isSyncEnabled()
                || raw.getBoolean("island.cross-server.enabled")) {
            throw new IllegalArgumentException("独立版 Aubade 使用本插件数据源与单服世界池。请关闭共享数据源和跨服配置。");
        }
    }

    @Override
    public void onDisable() {
        getServer().getServicesManager().unregisterAll(this);
        try {
            if (removePlaceholder != null) removePlaceholder.run();
            if (core != null && core.lifecycleManager() != null) core.lifecycleManager().onDisable();
        } finally {
            if (ax != null) ax.shutdown();
            AubadeCore.set(null);
        }
    }
}
