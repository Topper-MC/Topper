package me.hsgamer.topper.template.displaynumber;

import me.hsgamer.topper.query.simple.SimpleQueryDisplay;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class NumberDisplay {
    private static final String FORMAT_QUERY_DECIMAL = "decimal";
    private static final String FORMAT_QUERY_SHORTEN = "shorten";
    private static final Map<String, DisplayFormatter> DISPLAY_FORMATTERS = new ConcurrentHashMap<>();
    private static final Map<String, Function<Number, String>> FORMATTER_CACHE = new ConcurrentHashMap<>();

    static {
        register(FORMAT_QUERY_SHORTEN, NumberDisplayFormatters::createShortenFormatter);
        register(FORMAT_QUERY_DECIMAL, NumberDisplayFormatters::createDecimalFormatter);
    }

    private NumberDisplay() {
        // Prevent instantiation
    }

    public static Runnable register(String type, DisplayFormatter formatter) {
        if (type == null || type.isEmpty()) {
            throw new IllegalArgumentException("Display type must not be empty");
        }
        DISPLAY_FORMATTERS.put(type, formatter);
        FORMATTER_CACHE.clear();
        return () -> {
            DISPLAY_FORMATTERS.remove(type, formatter);
            FORMATTER_CACHE.clear();
        };
    }

    public static @NotNull Function<Number, String> getFormatter(@NotNull String formatQuery) {
        return FORMATTER_CACHE.computeIfAbsent(formatQuery, NumberDisplay::createFormatter);
    }

    public static <K, V extends Number> @NotNull SimpleQueryDisplay<K, V> create(
            Function<@Nullable K, String> nameMapper,
            Function<@Nullable K, String> keyMapper,
            Supplier<String> nullValueSupplier,
            Supplier<String> defaultFormatQuerySupplier
    ) {
        return new SimpleNumberDisplay<>(nameMapper, keyMapper, nullValueSupplier, defaultFormatQuerySupplier);
    }

    private static Function<Number, String> createFormatter(String formatQuery) {
        if (formatQuery.isEmpty()) {
            return NumberDisplayFormatters.createDefaultFormatter(formatQuery);
        }

        Map.Entry<String, DisplayFormatter> matched = null;
        for (Map.Entry<String, DisplayFormatter> entry : DISPLAY_FORMATTERS.entrySet()) {
            String type = entry.getKey();
            if (formatQuery.startsWith(type)) {
                String suffix = formatQuery.substring(type.length());
                if (suffix.isEmpty() || suffix.startsWith("&") || suffix.startsWith(":")) {
                    if (matched == null || type.length() > matched.getKey().length()) {
                        matched = entry;
                    }
                }
            }
        }
        if (matched != null) {
            String settingsQuery = formatQuery.substring(matched.getKey().length());
            Function<Number, String> formatter = matched.getValue().create(getSettings(settingsQuery));
            return formatter != null ? formatter : n -> "INVALID_FORMAT";
        }

        return NumberDisplayFormatters.createDefaultFormatter(formatQuery);
    }

    private static Map<String, String> getSettings(String query) {
        if (query.isEmpty()) {
            return Collections.emptyMap();
        }

        // Handle prefix-setting separator if exists
        if (query.startsWith(":")) {
            query = query.substring(1);
        }

        final String separator = "&";
        final String keyValueSeparator = "=";
        return Arrays.stream(query.split(Pattern.quote(separator)))
                .map(s -> s.split(Pattern.quote(keyValueSeparator), 2))
                .filter(a -> a.length == 2)
                .collect(Collectors.toMap(a -> a[0], a -> a[1], (a, b) -> a));
    }

    @FunctionalInterface
    public interface DisplayFormatter {
        Function<Number, String> create(Map<String, String> settings);
    }
}
