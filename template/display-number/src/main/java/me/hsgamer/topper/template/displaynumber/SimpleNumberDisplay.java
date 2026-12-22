package me.hsgamer.topper.template.displaynumber;

import me.hsgamer.topper.query.simple.SimpleQueryDisplay;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Function;
import java.util.function.Supplier;

final class SimpleNumberDisplay<K, V extends Number> implements SimpleQueryDisplay<K, V> {
    private final Function<@Nullable K, String> nameMapper;
    private final Function<@Nullable K, String> keyMapper;
    private final Supplier<String> nullValueSupplier;
    private final Supplier<String> defaultFormatQuerySupplier;

    SimpleNumberDisplay(
            Function<@Nullable K, String> nameMapper,
            Function<@Nullable K, String> keyMapper,
            Supplier<String> nullValueSupplier,
            Supplier<String> defaultFormatQuerySupplier
    ) {
        this.nameMapper = nameMapper;
        this.keyMapper = keyMapper;
        this.nullValueSupplier = nullValueSupplier;
        this.defaultFormatQuerySupplier = defaultFormatQuerySupplier;
    }

    @Override
    public @NotNull String getDisplayName(@Nullable K key) {
        return nameMapper.apply(key);
    }

    @Override
    public @NotNull String getDisplayKey(@Nullable K key) {
        return keyMapper.apply(key);
    }

    @Override
    public @NotNull String getDisplayValue(@Nullable V value, @NotNull String formatQuery) {
        if (value == null) {
            return nullValueSupplier.get();
        }
        if (formatQuery.isEmpty()) {
            formatQuery = defaultFormatQuerySupplier.get();
        }
        if (formatQuery.equals("raw")) {
            return String.valueOf(value);
        }
        return NumberDisplay.getFormatter(formatQuery).apply(value);
    }
}
