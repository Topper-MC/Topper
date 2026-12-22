package me.hsgamer.topper.template.displaynumber;

import me.hsgamer.topper.value.timeformat.DateTimeFormatters;
import me.hsgamer.topper.value.timeformat.DurationTimeFormatters;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

public final class TimeNumberDisplayFormatters {
    public static final String TYPE = "time";

    private TimeNumberDisplayFormatters() {
        // Prevent instantiation
    }

    public static Runnable register() {
        return NumberDisplay.register(TYPE, TimeNumberDisplayFormatters::createFormatter);
    }

    private static Function<Number, String> createFormatter(Map<String, String> settings) {
        String unitString = Optional.ofNullable(settings.get("unit")).orElse("ticks");
        Function<Number, Long> toMillis;
        if (unitString.equalsIgnoreCase("ticks")) {
            toMillis = n -> n.longValue() * 50;
        } else {
            try {
                TimeUnit unit = TimeUnit.valueOf(unitString.toUpperCase(Locale.ENGLISH));
                toMillis = n -> unit.toMillis(n.longValue());
            } catch (IllegalArgumentException e) {
                return n -> "INVALID_UNIT";
            }
        }

        String type = Optional.ofNullable(settings.get("type")).orElse("duration");
        Optional<String> patternOptional = Optional.ofNullable(settings.get("pattern"));
        if (type.equalsIgnoreCase("time")) {
            String pattern = patternOptional.orElse("RFC_1123_DATE_TIME");
            Optional<DateTimeFormatter> formatterOptional = DateTimeFormatters.getFormatter(pattern);
            if (!formatterOptional.isPresent()) {
                return n -> "INVALID_FORMAT";
            }
            DateTimeFormatter formatter = formatterOptional.get().withZone(ZoneId.systemDefault());

            return n -> {
                long millis = toMillis.apply(n.longValue());
                try {
                    return formatter.format(Instant.ofEpochMilli(millis));
                } catch (DateTimeException e) {
                    return "CANNOT_FORMAT";
                }
            };
        } else if (type.equalsIgnoreCase("duration")) {
            String pattern = patternOptional.orElse("default");
            if (pattern.equalsIgnoreCase("default")) {
                return toMillis.andThen(millis -> DurationTimeFormatters.formatDuration(millis, "HH:mm:ss"));
            } else if (pattern.equalsIgnoreCase("word")) {
                return toMillis.andThen(millis -> DurationTimeFormatters.formatDurationWords(millis, true, true));
            } else if (pattern.equalsIgnoreCase("short")) {
                return toMillis.andThen(millis -> DurationTimeFormatters.formatDuration(millis, "[H:]m:ss"));
            } else if (pattern.equalsIgnoreCase("short-word")) {
                return toMillis.andThen(millis -> DurationTimeFormatters.formatDuration(millis, "[d'd 'H'h 'm'm 's's']"));
            } else {
                return toMillis.andThen(millis -> DurationTimeFormatters.formatDuration(millis, pattern));
            }
        } else {
            return n -> "INVALID_TYPE";
        }
    }
}
