package xuanmo.aubade.core.integration;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Set;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import xuanmo.arcartxsuite.api.currency.CurrencyBridgeAPI;
import xuanmo.arcartxsuite.api.currency.CurrencyDefinition;
import xuanmo.arcartxsuite.api.currency.CurrencyTransactionResult;

public final class VaultCurrency implements CurrencyBridgeAPI {
    private final JavaPlugin plugin;

    public VaultCurrency(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    private Economy provider() {
        return plugin.getServer().getServicesManager().load(Economy.class);
    }

    private CurrencyDefinition money(Economy economy) {
        int digits = economy.fractionalDigits();
        int scale = digits < 0 ? 8 : Math.min(digits, 8);
        return new CurrencyDefinition("money", "Vault", economy.currencyNamePlural(), scale, "", "", "", "");
    }

    @Override
    public CurrencyBridge bridge(String id) {
        Economy economy = provider();
        if (!"money".equalsIgnoreCase(id) || economy == null || !economy.isEnabled()) return null;
        return new CurrencyBridge() {
            @Override public CurrencyDefinition definition() { return money(economy); }
            @Override public boolean available() { return economy.isEnabled(); }
            @Override public String unavailableReason() { return "Vault 货币服务不可用"; }

            @Override
            public BigDecimal balance(Player player) {
                return BigDecimal.valueOf(economy.getBalance(player));
            }

            @Override
            public CurrencyTransactionResult withdraw(Player player, BigDecimal amount) {
                if (!available() || !supportsExactAmount(amount)) {
                    return CurrencyTransactionResult.failure("货币服务或金额精度无效");
                }
                var result = economy.withdrawPlayer(player, amount.doubleValue());
                return result.transactionSuccess() ? CurrencyTransactionResult.ok()
                        : CurrencyTransactionResult.failure(result.errorMessage);
            }

            @Override
            public CurrencyTransactionResult deposit(Player player, BigDecimal amount) {
                if (!available() || !supportsExactAmount(amount)) {
                    return CurrencyTransactionResult.failure("货币服务或金额精度无效");
                }
                var result = economy.depositPlayer(player, amount.doubleValue());
                return result.transactionSuccess() ? CurrencyTransactionResult.ok()
                        : CurrencyTransactionResult.failure(result.errorMessage);
            }
        };
    }

    @Override
    public CurrencyDefinition definition(String id) {
        var bridge = bridge(id);
        return bridge == null ? null : bridge.definition();
    }

    @Override
    public Collection<CurrencyDefinition> definitions() {
        var definition = definition("money");
        return definition == null ? Set.of() : Set.of(definition);
    }

    @Override
    public Set<String> currencyIds() {
        return definitions().isEmpty() ? Set.of() : Set.of("money");
    }

    @Override
    public String format(String id, BigDecimal amount) {
        Economy economy = provider();
        return economy != null && "money".equalsIgnoreCase(id) ? economy.format(amount.doubleValue()) : amount.toPlainString();
    }
}
