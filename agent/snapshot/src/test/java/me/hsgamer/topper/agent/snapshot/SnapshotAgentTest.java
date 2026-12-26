package me.hsgamer.topper.agent.snapshot;

import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

public class SnapshotAgentTest {
    @Test
    public void reusesIndexMapWhenKeyOrderIsUnchanged() {
        TestSnapshotAgent agent = new TestSnapshotAgent();
        agent.setComparator(Comparator.naturalOrder());
        agent.data.add(new AbstractMap.SimpleImmutableEntry<>("a", 2));
        agent.data.add(new AbstractMap.SimpleImmutableEntry<>("b", 1));

        agent.run();
        Snapshot<String, Integer> first = agent.getSnapshot();
        assertEquals(2, first.size());
        assertEquals(0, first.getIndex("b"));
        assertEquals(1, first.getIndex("a"));
        Map<String, Integer> firstIndex = first.getIndexMap();

        agent.data.clear();
        agent.data.add(new AbstractMap.SimpleImmutableEntry<>("a", 4));
        agent.data.add(new AbstractMap.SimpleImmutableEntry<>("b", 3));
        agent.dirty = true;
        agent.run();
        Snapshot<String, Integer> second = agent.getSnapshot();
        assertSame(firstIndex, second.getIndexMap());
        assertEquals(4, second.getByIndex(1).orElseThrow(AssertionError::new).getValue());

        agent.data.clear();
        agent.data.add(new AbstractMap.SimpleImmutableEntry<>("a", 1));
        agent.data.add(new AbstractMap.SimpleImmutableEntry<>("b", 5));
        agent.dirty = true;
        agent.run();
        Snapshot<String, Integer> third = agent.getSnapshot();
        assertNotSame(firstIndex, third.getIndexMap());
        assertEquals(0, third.getIndex("a"));
        assertEquals(1, third.getIndex("b"));
    }

    private static final class TestSnapshotAgent extends SnapshotAgent<String, Integer> {
        private final List<Map.Entry<String, Integer>> data = new ArrayList<>();
        private boolean dirty = true;

        @Override
        protected Stream<Map.Entry<String, Integer>> getDataStream() {
            return data.stream();
        }

        @Override
        protected boolean needUpdate() {
            boolean result = dirty;
            dirty = false;
            return result;
        }
    }
}
