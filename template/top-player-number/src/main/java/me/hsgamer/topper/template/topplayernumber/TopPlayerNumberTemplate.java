package me.hsgamer.topper.template.topplayernumber;

import me.hsgamer.topper.agent.core.AgentHolder;
import me.hsgamer.topper.query.simple.SimpleQueryDisplay;
import me.hsgamer.topper.storage.core.DataStorage;
import me.hsgamer.topper.template.topplayernumber.holder.NumberTopHolder;
import me.hsgamer.topper.template.topplayernumber.manager.TopManager;
import me.hsgamer.topper.template.topplayernumber.manager.TopQueryManager;
import me.hsgamer.topper.value.core.ValueProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.text.DecimalFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

public abstract class TopPlayerNumberTemplate {
    private final Settings settings;
    private final TopManager topManager;
    private final TopQueryManager topQueryManager;

    protected TopPlayerNumberTemplate(Settings settings) {
        this.settings = settings;
        this.topManager = new TopManager(this);
        this.topQueryManager = new TopQueryManager(this);
    }

    public abstract Function<String, DataStorage<UUID, Double>> getStorageSupplier();

    public abstract Optional<ValueProvider<UUID, Double>> createValueProvider(Map<String, Object> settings);

    public abstract Runnable bindTask(AgentHolder<UUID, Double> holder, Runnable runnable, NumberTopHolder.TaskType taskType, Map<String, Object> settings);

    public abstract void logWarning(String message, @Nullable Throwable throwable);

    public abstract String getName(UUID uuid);

    public SimpleQueryDisplay<UUID, Double> createQueryDisplay(String name, NumberTopHolder.Settings settings) {
        ThreadLocal<DecimalFormat> defaultFormat = ThreadLocal.withInitial(() -> new DecimalFormat("#.##"));
        return new SimpleQueryDisplay<UUID, Double>() {
            @Override
            public @NotNull String getDisplayName(@Nullable UUID uuid) {
                return uuid == null ? settings.displayNullName() : getName(uuid);
            }

            @Override
            public @NotNull String getDisplayKey(@Nullable UUID uuid) {
                return uuid == null ? settings.displayNullUuid() : uuid.toString();
            }

            @Override
            public @NotNull String getDisplayValue(@Nullable Double value, @NotNull String formatQuery) {
                if (value == null) {
                    return settings.displayNullValue();
                }
                if (formatQuery.isEmpty()) {
                    formatQuery = settings.defaultValueDisplay();
                }
                if (formatQuery.equals("raw")) {
                    return String.valueOf(value);
                }
                if (formatQuery.isEmpty()) {
                    return defaultFormat.get().format(value);
                }
                try {
                    return new DecimalFormat(formatQuery).format(value);
                } catch (IllegalArgumentException e) {
                    return "INVALID_FORMAT";
                }
            }
        };
    }

    public void logWarning(String message) {
        logWarning(message, null);
    }

    public void modifyNotifiers(NumberTopHolder holder) {

    }

    public void enable() {
        topManager.enable();
    }

    public void disable() {
        topManager.disable();
    }

    public Settings getSettings() {
        return settings;
    }

    public TopManager getTopManager() {
        return topManager;
    }

    public TopQueryManager getTopQueryManager() {
        return topQueryManager;
    }

    public interface Settings {
        Map<String, NumberTopHolder.Settings> holders();

        int taskSaveEntryPerTick();

        int taskUpdateEntryPerTick();

        int taskUpdateMaxSkips();
    }
}
