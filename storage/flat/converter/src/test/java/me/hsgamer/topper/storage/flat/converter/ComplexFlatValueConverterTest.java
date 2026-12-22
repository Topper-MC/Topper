package me.hsgamer.topper.storage.flat.converter;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class ComplexFlatValueConverterTest {
    @Test
    public void splitsWithLiteralSeparator() {
        ComplexFlatValueConverter<Pair> converter = ComplexFlatValueConverter.<Pair>builder()
                .stringSeparator("||")
                .constructor(Pair::new)
                .entry(new SimpleFlatValueConverter<>(s -> s, s -> s), pair -> pair.first, (pair, value) -> {
                    pair.first = value;
                    return pair;
                })
                .entry(new SimpleFlatValueConverter<>(s -> s, s -> s), pair -> pair.second, (pair, value) -> {
                    pair.second = value;
                    return pair;
                })
                .build();

        Pair pair = new Pair();
        pair.first = "a";
        String text = converter.toString(pair);
        assertEquals("a||", text);

        Pair parsed = converter.fromString(text);
        assertEquals("a", parsed.first);
        assertEquals("", parsed.second);
        assertNull(converter.fromString("a|b"));
        assertNull(converter.fromString("a"));
    }

    private static final class Pair {
        private String first = "";
        private String second = "";
    }
}
