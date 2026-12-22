package me.hsgamer.topper.template.displaynumber;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;

final class NumberDisplayFormatters {
    private NumberDisplayFormatters() {
        // Prevent instantiation
    }

    static Function<Number, String> createDefaultFormatter(String formatQuery) {
        if (formatQuery.isEmpty()) {
            ThreadLocal<DecimalFormat> threadLocalFormat = ThreadLocal.withInitial(() -> new DecimalFormat("#.##"));
            return n -> threadLocalFormat.get().format(n);
        }

        try {
            new DecimalFormat(formatQuery); // validate the pattern eagerly
            ThreadLocal<DecimalFormat> threadLocalFormat = ThreadLocal.withInitial(() -> new DecimalFormat(formatQuery));
            return n -> threadLocalFormat.get().format(n);
        } catch (IllegalArgumentException e) {
            return n -> "INVALID_FORMAT";
        }
    }

    static Function<Number, String> createShortenFormatter(Map<String, String> settings) {
        NavigableMap<Double, String> suffixMap = new TreeMap<>();
        if (settings.isEmpty()) {
            suffixMap.put(1000.0, "k");
            suffixMap.put(1000000.0, "M");
            suffixMap.put(1000000000.0, "B");
            suffixMap.put(1000000000000.0, "T");
        } else {
            for (Map.Entry<String, String> entry : settings.entrySet()) {
                try {
                    double threshold = Double.parseDouble(entry.getKey());
                    String suffix = entry.getValue();
                    suffixMap.put(threshold, suffix);
                } catch (NumberFormatException ignored) {
                    return n -> "INVALID_NUMBER_FOR_SHORTEN_SUFFIX";
                }
            }
        }
        return n -> {
            double value = n.doubleValue();
            if (suffixMap.isEmpty()) {
                if (value == (long) value) {
                    return String.format(Locale.ENGLISH, "%,d", (long) value);
                } else {
                    BigDecimal bd = BigDecimal.valueOf(value);
                    bd = bd.setScale(2, RoundingMode.DOWN);
                    return bd.stripTrailingZeros().toPlainString();
                }
            }

            boolean isNegative = value < 0;
            double absValue = Math.abs(value);

            Map.Entry<Double, String> entry = suffixMap.floorEntry(absValue);
            if (entry == null || entry.getKey() == 0) {
                if (absValue == (long) absValue) {
                    return (isNegative ? "-" : "") + String.format(Locale.ENGLISH, "%,d", (long) absValue);
                } else {
                    BigDecimal bd = BigDecimal.valueOf(absValue);
                    bd = bd.setScale(2, RoundingMode.DOWN);
                    String formatted = bd.stripTrailingZeros().toPlainString();
                    return (isNegative ? "-" : "") + formatted;
                }
            }

            double threshold = entry.getKey();
            String suffix = entry.getValue();
            BigDecimal divided = BigDecimal.valueOf(absValue)
                    .divide(BigDecimal.valueOf(threshold), 10, RoundingMode.DOWN);

            divided = divided.setScale(2, RoundingMode.DOWN);
            String formatted = divided.stripTrailingZeros().toPlainString();

            return (isNegative ? "-" : "") + formatted + suffix;
        };
    }

    static Function<Number, String> createDecimalFormatter(Map<String, String> settings) {
        final Optional<Character> decimalSeparatorOpt = Optional.ofNullable(settings.get("decimalSeparator"))
                .filter(s -> !s.isEmpty())
                .map(s -> s.charAt(0));
        final Optional<Character> groupingSeparatorOpt = Optional.ofNullable(settings.get("groupingSeparator"))
                .filter(s -> !s.isEmpty())
                .map(s -> s.charAt(0));
        final Optional<Integer> groupingSizeOpt = Optional.ofNullable(settings.get("groupingSize"))
                .flatMap(s -> {
                    try {
                        return Optional.of(Integer.parseInt(s));
                    } catch (NumberFormatException e) {
                        return Optional.empty();
                    }
                });
        final Optional<Integer> maximumFractionDigitsOpt = Optional.ofNullable(settings.get("maximumFractionDigits"))
                .flatMap(s -> {
                    try {
                        return Optional.of(Integer.parseInt(s));
                    } catch (NumberFormatException e) {
                        return Optional.empty();
                    }
                });

        ThreadLocal<DecimalFormat> threadLocalFormat = ThreadLocal.withInitial(() -> {
            DecimalFormatSymbols sym = new DecimalFormatSymbols();
            decimalSeparatorOpt.ifPresent(sym::setDecimalSeparator);
            groupingSeparatorOpt.ifPresent(sym::setGroupingSeparator);
            DecimalFormat fmt = new DecimalFormat();
            fmt.setRoundingMode(RoundingMode.HALF_EVEN);
            groupingSeparatorOpt.ifPresent(c -> fmt.setGroupingUsed(true));
            groupingSizeOpt.ifPresent(fmt::setGroupingSize);
            maximumFractionDigitsOpt.ifPresent(fmt::setMaximumFractionDigits);
            fmt.setDecimalFormatSymbols(sym);
            return fmt;
        });
        return n -> threadLocalFormat.get().format(n);
    }
}
