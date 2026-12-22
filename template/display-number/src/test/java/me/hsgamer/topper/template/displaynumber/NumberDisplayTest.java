package me.hsgamer.topper.template.displaynumber;

import me.hsgamer.topper.query.simple.SimpleQueryDisplay;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class NumberDisplayTest {
    @Test
    public void createsDisplayAndRegistersCustomFormatter() {
        Runnable unregister = NumberDisplay.register("custom-test", settings -> {
            String prefix = settings.getOrDefault("prefix", "");
            return n -> prefix + n.intValue();
        });
        try {
            SimpleQueryDisplay<String, Double> display = NumberDisplay.create(
                    key -> key == null ? "null-name" : key,
                    key -> key == null ? "null-key" : key.toUpperCase(),
                    () -> "null-value",
                    () -> ""
            );

            assertEquals("null-name", display.getDisplayName(null));
            assertEquals("null-key", display.getDisplayKey(null));
            assertEquals("A", display.getDisplayKey("a"));
            assertEquals("null-value", display.getDisplayValue(null, ""));
            assertEquals("42.34", display.getDisplayValue(42.341, ""));
            assertEquals("42.341", display.getDisplayValue(42.341, "raw"));
            assertEquals("x7", display.getDisplayValue(7.0, "custom-test&prefix=x"));
            assertEquals("7", display.getDisplayValue(7.0, "custom-test"));
            assertEquals("12.34", display.getDisplayValue(12.341, "decimal&maximumFractionDigits=2"));
        } finally {
            unregister.run();
        }
    }

    @Test
    public void registersTimeFormattersSeparately() {
        Runnable unregister = TimeNumberDisplayFormatters.register();
        try {
            SimpleQueryDisplay<String, Double> display = NumberDisplay.create(
                    key -> key == null ? "null-name" : key,
                    key -> key == null ? "null-key" : key.toUpperCase(),
                    () -> "null-value",
                    () -> ""
            );
            assertEquals("2024", display.getDisplayValue(1717200000000.0, "time&unit=milliseconds&type=time&pattern=yyyy"));
        } finally {
            unregister.run();
        }
    }
}
