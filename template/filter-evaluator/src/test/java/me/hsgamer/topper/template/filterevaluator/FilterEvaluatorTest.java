package me.hsgamer.topper.template.filterevaluator;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

public class FilterEvaluatorTest {
    @Test
    public void compilesAndAppliesFilters() {
        FilterEvaluator<String> evaluator = new FilterEvaluator<>();
        Runnable remove = evaluator.addFilter((key, value) -> key.equals(value) ? FilterEvaluator.State.TRUE : FilterEvaluator.State.FALSE, "match");

        assertEquals(FilterEvaluator.State.TRUE, evaluator.apply("a", evaluator.compile("match:a")));
        assertEquals(FilterEvaluator.State.FALSE, evaluator.apply("b", evaluator.compile("MATCH: a ")));
        assertEquals(FilterEvaluator.State.UNKNOWN, evaluator.apply("a", evaluator.compile("unknown:x")));
        assertEquals(FilterEvaluator.State.UNKNOWN, evaluator.apply("a", evaluator.compile(" ")));
        assertNull(evaluator.compile(null));

        remove.run();
        assertEquals(FilterEvaluator.State.UNKNOWN, evaluator.apply("a", evaluator.compile("match:a")));
    }

    @Test
    public void combinesStates() {
        FilterEvaluator<String> evaluator = new FilterEvaluator<>();
        evaluator.addFilter((key, value) -> FilterEvaluator.State.UNKNOWN, "test");
        assertEquals(FilterEvaluator.State.UNKNOWN, evaluator.apply("a", evaluator.compile("test:x")));

        evaluator.addFilter((key, value) -> FilterEvaluator.State.TRUE, "test");
        assertEquals(FilterEvaluator.State.TRUE, evaluator.apply("a", evaluator.compile("test:x")));

        evaluator.clear();
        assertEquals(FilterEvaluator.State.UNKNOWN, evaluator.apply("a", evaluator.compile("test:x")));
    }

    @Test
    public void appliesAllFilters() {
        FilterEvaluator<String> evaluator = new FilterEvaluator<>();
        evaluator.addFilter((key, value) -> value.equals("yes") ? FilterEvaluator.State.TRUE : FilterEvaluator.State.FALSE, "test");

        assertEquals(FilterEvaluator.State.TRUE, evaluator.applyAll("a", Arrays.asList(
                evaluator.compile("test:no"),
                evaluator.compile("test:yes")
        )));
        assertEquals(FilterEvaluator.State.FALSE, evaluator.applyAll("a", Arrays.asList(
                evaluator.compile("test:no"),
                evaluator.compile("unknown:x")
        )));
        assertEquals(FilterEvaluator.State.UNKNOWN, evaluator.applyAll("a", Collections.singletonList(
                evaluator.compile("unknown:x")
        )));
    }
}
