package xuanmo.aubade.core.integration;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import priv.seventeen.artist.arcartx.api.ArcartXAPI;
import priv.seventeen.artist.arcartx.core.ui.ArcartXUIRegistry;
import priv.seventeen.artist.arcartx.core.ui.adapter.ArcartXUI;
import priv.seventeen.artist.arcartx.core.ui.adapter.CallBackType;
import priv.seventeen.artist.arcartx.event.client.ClientInitializedEvent;
import priv.seventeen.artist.arcartx.nms.ItemBridge;
import xuanmo.arcartxsuite.api.ClientPacketHandler;
import xuanmo.arcartxsuite.api.bridge.ItemBridgeAPI;
import xuanmo.arcartxsuite.api.bridge.PacketBridgeAPI;

/** Aubade's AX binding. Incoming operations are accepted only on an acknowledged Aubade screen. */
public final class StandaloneAx implements PacketBridgeAPI, ItemBridgeAPI, Listener {
    private record View(UUID player, String id) {}
    private final JavaPlugin plugin;
    private final ArcartXUIRegistry registry = ArcartXAPI.getUIRegistry();
    private final Map<String, ArcartXUI> screens = new HashMap<>();
    private final Set<UUID> ready = new HashSet<>();
    private final Set<View> open = new HashSet<>();
    private final Set<View> requested = new HashSet<>();
    private final Map<String, Consumer<Player>> onOpen = new HashMap<>();
    private final Map<String, Consumer<Player>> onClose = new HashMap<>();
    private final Map<View, Runnable> once = new HashMap<>();
    private ClientPacketHandler dispatcher;
    private int registrations;
    private boolean active = true;

    public StandaloneAx(JavaPlugin plugin) {
        this.plugin = plugin;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            var client = ArcartXAPI.getEntityManager().getPlayer(player);
            if (client != null && client.getEncryptor() != null) ready.add(player.getUniqueId());
        }
    }

    public void dispatcher(ClientPacketHandler dispatcher) {
        this.dispatcher = dispatcher;
    }

    @EventHandler
    public void onClientStart(ClientInitializedEvent.Start event) {
        main(() -> forget(event.getPlayer()));
    }

    @EventHandler
    public void onClientReady(ClientInitializedEvent.End event) {
        main(() -> ready.add(event.getPlayer().getUniqueId()));
    }

    @EventHandler
    public void onClientReload(ClientInitializedEvent.Reload event) {
        main(() -> ready.add(event.getPlayer().getUniqueId()));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        forget(event.getPlayer());
    }

    private void forget(Player player) {
        UUID id = player.getUniqueId();
        ready.remove(id);
        open.removeIf(view -> view.player().equals(id));
        requested.removeIf(view -> view.player().equals(id));
        once.keySet().removeIf(view -> view.player().equals(id));
    }

    private void main(Runnable action) {
        if (!active || !plugin.isEnabled()) return;
        if (Bukkit.isPrimaryThread()) action.run();
        else Bukkit.getScheduler().runTask(plugin, () -> {
            if (active) action.run();
        });
    }

    @Override
    public UiRegistrationResult registerOrReloadUi(String configuredId, File file) {
        String id = "Aubade:" + PacketBridgeAPI.normalizeUiId(configuredId, file);
        try {
            YamlConfiguration definition = new YamlConfiguration();
            definition.load(file);
            if (registry.get(id) != null && registry.get(id) == screens.get(id)) unregisterUi(id);
            ArcartXUI adapter = registry.register(id, definition);
            if (adapter == null) return UiRegistrationResult.failure(id, "ArcartX 未登记界面");
            screens.put(id, adapter);
            registrations++;
            adapter.registerCallBack(CallBackType.OPEN, data -> main(() -> {
                Player player = data.player();
                View view = new View(player.getUniqueId(), id);
                if (screens.get(id) != adapter || !requested.remove(view) || !ready.contains(view.player())) return;
                open.add(view);
                Consumer<Player> callback = onOpen.get(id);
                if (callback != null) callback.accept(player);
                Runnable pending = once.remove(view);
                if (pending != null) pending.run();
            }));
            adapter.registerCallBack(CallBackType.CLOSE, data -> main(() -> {
                View view = new View(data.player().getUniqueId(), id);
                if (screens.get(id) != adapter || !open.remove(view)) return;
                once.remove(view);
                Consumer<Player> callback = onClose.get(id);
                if (callback != null) callback.accept(data.player());
            }));
            adapter.registerCallBack(CallBackType.PACKET, data -> main(() -> {
                if (screens.get(id) != adapter || !isUiOpen(data.player(), id) || dispatcher == null) return;
                List<String> values = data.data();
                String identifier = data.identifier();
                if (identifier == null || identifier.length() > 64 || values == null || values.size() > 6
                        || values.stream().anyMatch(value -> value == null || value.length() > 128)) return;
                dispatcher.handleClientPacket(data.player(), identifier, values);
            }));
            return new UiRegistrationResult(true, id, id, "register", "");
        } catch (Exception error) {
            return UiRegistrationResult.failure(id, error.getMessage());
        }
    }

    @Override
    public boolean openUi(Player player, String id) {
        ArcartXUI screen = screens.get(id);
        if (!isAvailable() || !player.isOnline() || !ready.contains(player.getUniqueId())
                || screen == null || registry.get(id) != screen) return false;
        View view = new View(player.getUniqueId(), id);
        if (!open.contains(view) && requested.add(view)) {
            registry.open(player, id);
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (requested.remove(view)) once.remove(view);
            }, 100L);
        }
        return true;
    }

    @Override
    public boolean closeUi(Player player, String id) {
        if (!screens.containsKey(id)) return false;
        View view = new View(player.getUniqueId(), id);
        requested.remove(view);
        once.remove(view);
        if (open.remove(view)) {
            Consumer<Player> callback = onClose.get(id);
            if (callback != null) callback.accept(player);
        }
        registry.close(player, id);
        return true;
    }

    @Override
    public boolean isUiOpen(Player player, String id) {
        return active && screens.containsKey(id) && registry.get(id) == screens.get(id)
                && open.contains(new View(player.getUniqueId(), id));
    }

    @Override
    public boolean sendPacket(Player player, String id, String handler, Object payload) {
        if (!isUiOpen(player, id)) return false;
        registry.sendPacket(player, id, handler, payload);
        return true;
    }

    @Override
    public boolean unregisterUi(String id) {
        ArcartXUI screen = screens.remove(id);
        if (screen == null) return false;
        if (registry.get(id) == screen) registry.unregister(id);
        open.removeIf(view -> view.id().equals(id));
        requested.removeIf(view -> view.id().equals(id));
        once.keySet().removeIf(view -> view.id().equals(id));
        onOpen.remove(id);
        onClose.remove(id);
        return true;
    }

    @Override
    public boolean openUiWithCallback(Player player, String id, Runnable callback) {
        if (isUiOpen(player, id)) {
            callback.run();
            return true;
        }
        if (!openUi(player, id)) return false;
        once.put(new View(player.getUniqueId(), id), callback);
        return true;
    }

    @Override
    public boolean registerUiOpenCallback(String id, Consumer<Player> callback) {
        if (!screens.containsKey(id)) return false;
        onOpen.put(id, callback);
        return true;
    }

    @Override
    public void unregisterUiOpenCallback(String id, Consumer<Player> callback) {
        onOpen.remove(id, callback);
    }

    @Override
    public boolean registerUiCloseCallback(String id, Consumer<Player> callback) {
        if (!screens.containsKey(id)) return false;
        onClose.put(id, callback);
        return true;
    }

    @Override
    public void unregisterUiCloseCallback(String id) {
        onClose.remove(id);
    }

    @Override public boolean isAvailable() { return active && plugin.getServer().getPluginManager().isPluginEnabled("ArcartX"); }
    @Override public boolean initialize() { return isAvailable(); }
    @Override public String describePacketMode() { return "ArcartX 2.10"; }
    @Override public void resetUiRegistrationCount() { registrations = 0; }
    @Override public int successfulUiRegistrationCount() { return registrations; }
    @Override public boolean openUiUnsafe(Player player, String id) { return openUi(player, id); }
    @Override public boolean openUiUnsafeWithCallback(Player player, String id, Runnable cb) { return openUiWithCallback(player, id, cb); }
    @Override public boolean closeUiUnsafe(Player player, String id) { return closeUi(player, id); }
    @Override public boolean sendChatCard(Player player, String card, Map<String, String> data) { return false; }

    @Override
    public boolean openUiAll(Player player, List<String> ids) {
        boolean handled = false;
        for (String id : ids) handled |= openUi(player, id);
        return handled;
    }

    @Override
    public boolean closeUiAll(Player player, List<String> ids) {
        boolean handled = false;
        for (String id : ids) handled |= closeUi(player, id);
        return handled;
    }

    @Override
    public boolean sendPacketToAll(Player player, List<String> ids, String handler, Object payload) {
        boolean handled = false;
        for (String id : ids) handled |= sendPacket(player, id, handler, payload);
        return handled;
    }

    @Override
    public Optional<String> itemToJson(ItemStack item) {
        return Optional.ofNullable(ItemBridge.INSTANCE.item2json(item));
    }

    @Override
    public void shutdown() {
        for (String id : Set.copyOf(screens.keySet())) unregisterUi(id);
        active = false;
        ready.clear();
        HandlerList.unregisterAll(this);
    }
}
