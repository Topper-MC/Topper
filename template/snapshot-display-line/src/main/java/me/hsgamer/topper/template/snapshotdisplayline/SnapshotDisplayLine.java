package me.hsgamer.topper.template.snapshotdisplayline;

import me.hsgamer.topper.agent.snapshot.SnapshotAgent;
import me.hsgamer.topper.query.simple.SimpleQueryDisplay;

import java.util.Map;
import java.util.function.Function;

public interface SnapshotDisplayLine<K, V> {
    SimpleQueryDisplay<K, V> getDisplay();

    SnapshotAgent<K, V> getSnapshotAgent();

    String getDisplayLine();

    default String display(int index /* 1-based */) {
        SnapshotAgent<K, V> snapshot = getSnapshotAgent();
        SimpleQueryDisplay<K, V> display = getDisplay();

        Map.Entry<K, V> entry = snapshot.getSnapshotByIndex(index - 1).orElse(null);
        String line = this.getDisplayLine()
                .replace("{index}", String.valueOf(index))
                .replace("{key}", display.getDisplayKey(entry == null ? null : entry.getKey()))
                .replace("{name}", display.getDisplayName(entry == null ? null : entry.getKey()));

        V value = entry == null ? null : entry.getValue();
        return replaceValuePlaceholders(line, formatType -> display.getDisplayValue(value, formatType));
    }

    static String replaceValuePlaceholders(String line, Function<String, String> valueReplacer) {
        StringBuilder builder = new StringBuilder(line.length());
        int cursor = 0;
        while (cursor < line.length()) {
            int open = line.indexOf("{value", cursor);
            if (open < 0) {
                builder.append(line, cursor, line.length());
                break;
            }
            int formatStart = open + "{value".length();
            int close = line.indexOf('}', formatStart);
            if (close < 0) {
                builder.append(line, cursor, line.length());
                break;
            }
            boolean emptyFormat = close == formatStart;
            if (!emptyFormat && line.charAt(formatStart) != '_') {
                builder.append(line, cursor, formatStart);
                cursor = formatStart;
                continue;
            }
            builder.append(line, cursor, open);
            String formatType = emptyFormat ? "" : line.substring(formatStart + 1, close);
            builder.append(valueReplacer.apply(formatType));
            cursor = close + 1;
        }
        return builder.toString();
    }
}
