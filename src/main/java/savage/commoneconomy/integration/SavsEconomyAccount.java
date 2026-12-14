package savage.commoneconomy.integration;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import java.util.UUID;
import com.mojang.authlib.GameProfile;
import eu.pb4.common.economy.api.EconomyAccount;
import eu.pb4.common.economy.api.EconomyCurrency;
import eu.pb4.common.economy.api.EconomyProvider;
import eu.pb4.common.economy.api.EconomyTransaction;
import savage.commoneconomy.EconomyManager;
import savage.commoneconomy.config.ConfigManager;
import savage.commoneconomy.util.NotificationHelper;
import savage.commoneconomy.util.TranslationHelper;
import java.math.BigDecimal;
import java.math.BigInteger;

public class SavsEconomyAccount implements EconomyAccount {
    private final GameProfile profile;
    private final EconomyCurrency currency;
    private final EconomyProvider provider;

    public SavsEconomyAccount(GameProfile profile, EconomyCurrency currency, EconomyProvider provider) {
        this.profile = profile;
        this.currency = currency;
        this.provider = provider;
    }

    @Override
    public Component name() {
        return Component.literal(profile.name());
    }

    @Override
    public UUID owner() {
        return profile.id();
    }

    @Override
    public Identifier id() {
        return Identifier.fromNamespaceAndPath("savs_common_economy", profile.id().toString());
    }

    @Override
    public EconomyCurrency currency() {
        return currency;
    }

    @Override
    public EconomyProvider provider() {
        return provider;
    }

    @Override
    public BigInteger balance() {
        // WARNING: Blocking call for API compatibility. 
        // We use join() here, but in practice the balance should be in our Caffeine cache.
        // Scale the balance up by 100 so the API sees cents as raw whole units.
        return EconomyManager.getInstance().getBalance(profile.id()).join()
            .multiply(new BigDecimal("100")).toBigInteger();
    }

    @Override
    public void setBalance(BigInteger value) {
        // Divide by 100 when receiving values from the API to translate raw units back into dollars.
        // Wait for the save, so a balance() right after this sees the new value.
        EconomyManager.getInstance().setBalance(profile.id(), toDollars(value)).join();
        if (currency instanceof SavsEconomyCurrency ecoCurrency) {
            sendFeedback(TranslationHelper.translate("api.economy.balance_set", ecoCurrency.formatValue(value, true)));
        }
    }

    // increaseBalance and decreaseBalance use addBalance/removeBalance, which change the stored
    // balance in one safe step. Reading balance() and then calling setBalance lost payments
    // when two arrived close together, because the second one started from the old balance.
    @Override
    public EconomyTransaction increaseBalance(BigInteger value) {
        boolean success = EconomyManager.getInstance().addBalance(profile.id(), toDollars(value)).join();
        BigInteger next = balance();
        if (!success) {
            return new EconomyTransaction.Simple(false, Component.literal("Transaction failed"), next, next, value, this);
        }
        if (currency instanceof SavsEconomyCurrency ecoCurrency) {
            sendFeedback(TranslationHelper.translate("api.economy.balance_add", ecoCurrency.formatValue(value, true)));
        }
        return new EconomyTransaction.Simple(true, Component.literal("Success"), next, next.subtract(value), value, this);
    }

    @Override
    public EconomyTransaction decreaseBalance(BigInteger value) {
        // removeBalance refuses, and returns false, when the balance is too low.
        boolean success = EconomyManager.getInstance().removeBalance(profile.id(), toDollars(value)).join();
        BigInteger next = balance();
        if (!success) {
            return new EconomyTransaction.Simple(false, Component.literal("Insufficient funds"), next, next, value.negate(), this);
        }
        if (currency instanceof SavsEconomyCurrency ecoCurrency) {
            sendFeedback(TranslationHelper.translate("api.economy.balance_subtract", ecoCurrency.formatValue(value, true)));
        }
        return new EconomyTransaction.Simple(true, Component.literal("Success"), next, next.add(value), value.negate(), this);
    }

    // The API counts in cents; the economy stores dollars.
    private static BigDecimal toDollars(BigInteger cents) {
        return new BigDecimal(cents).divide(new BigDecimal("100"));
    }

    private void sendFeedback(Component message) {
        net.minecraft.server.MinecraftServer server = savage.commoneconomy.SavsCommonEconomy.getServer();
        if (server != null) {
            net.minecraft.server.level.ServerPlayer player = server.getPlayerList().getPlayer(profile.id());
            if (player != null) {
                var mode = ConfigManager.getConfig().apiNotificationMode;
                server.execute(() -> {
                    NotificationHelper.send(player, message, mode);
                });
            }
        }
    }

    @Override
    public EconomyTransaction canDecreaseBalance(BigInteger value) {
        BigInteger current = balance();
        if (current.compareTo(value) >= 0) {
            return new EconomyTransaction.Simple(true, Component.literal("Success"), current.subtract(value), current, value.negate(), this);
        } else {
            return new EconomyTransaction.Simple(false, Component.literal("Insufficient funds"), current, current, value.negate(), this);
        }
    }

    @Override
    public EconomyTransaction canIncreaseBalance(BigInteger value) {
        BigInteger current = balance();
        return new EconomyTransaction.Simple(true, Component.literal("Success"), current.add(value), current, value, this);
    }
}
