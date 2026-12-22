package me.hsgamer.topper.template.snapshotdisplayline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class SnapshotDisplayLineTest {
    @Test
    public void replacesValuePlaceholders() {
        assertEquals(
                "value=[], shorten=[shorten], empty=[]",
                SnapshotDisplayLine.replaceValuePlaceholders(
                        "value={value}, shorten={value_shorten}, empty={value_}",
                        format -> "[" + format + "]"
                )
        );
        assertEquals(
                "{valuefoo} and []",
                SnapshotDisplayLine.replaceValuePlaceholders(
                        "{valuefoo} and {value}",
                        format -> "[" + format + "]"
                )
        );
        assertEquals("no {value", SnapshotDisplayLine.replaceValuePlaceholders("no {value", format -> "changed"));
    }
}
