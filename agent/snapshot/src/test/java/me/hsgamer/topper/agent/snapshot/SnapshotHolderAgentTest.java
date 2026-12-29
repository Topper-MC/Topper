package me.hsgamer.topper.agent.snapshot;

import me.hsgamer.topper.agent.core.AgentHolder;
import me.hsgamer.topper.agent.core.EntryEvent;
import me.hsgamer.topper.agent.core.HolderEvent;
import me.hsgamer.topper.agent.core.Notifier;
import me.hsgamer.topper.data.core.DataEntry;
import me.hsgamer.topper.data.core.DataHolder;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class SnapshotHolderAgentTest {
    @Test
    public void filtersEntriesWithoutStreams() {
        FakeHolder holder = new FakeHolder();
        holder.put("a", 2);
        holder.put("b", 1);
        holder.put("c", null);

        SnapshotHolderAgent<String, Integer> agent = new SnapshotHolderAgent<>(holder);
        agent.setComparator(Comparator.naturalOrder());
        agent.setDataFilter(entry -> entry.getValue() != null);
        agent.run();

        Snapshot<String, Integer> snapshot = agent.getSnapshot();
        assertEquals(2, snapshot.size());
        assertEquals(0, snapshot.getIndex("b"));
        assertEquals(1, snapshot.getIndex("a"));
        assertEquals(-1, snapshot.getIndex("c"));
    }

    private static final class FakeEntry implements DataEntry<String, Integer> {
        private final String key;
        private final FakeHolder holder;
        private Integer value;

        private FakeEntry(String key, Integer value, FakeHolder holder) {
            this.key = key;
            this.value = value;
            this.holder = holder;
        }

        @Override
        public String getKey() {
            return key;
        }

        @Override
        public Integer getValue() {
            return value;
        }

        @Override
        public void setValue(UnaryOperator<Integer> operator) {
            value = operator.apply(value);
        }

        @Override
        public DataHolder<String, Integer> getHolder() {
            return holder;
        }
    }

    private static final class FakeHolder implements AgentHolder<String, Integer> {
        private final Map<String, DataEntry<String, Integer>> entries = new LinkedHashMap<>();
        private final Notifier<EntryEvent<String, Integer>> entryNotifier = new Notifier<>();
        private final Notifier<HolderEvent> holderNotifier = new Notifier<>();

        private void put(String key, Integer value) {
            entries.put(key, new FakeEntry(key, value, this));
        }

        @Override
        public Notifier<EntryEvent<String, Integer>> getEntryNotifier() {
            return entryNotifier;
        }

        @Override
        public Notifier<HolderEvent> getHolderNotifier() {
            return holderNotifier;
        }

        @Override
        public Integer getDefaultValue() {
            return null;
        }

        @Override
        public DataEntry<String, Integer> getOrCreateEntry(String key, @Nullable Integer defaultValue) {
            return entries.computeIfAbsent(key, k -> new FakeEntry(k, defaultValue == null ? getDefaultValue() : defaultValue, this));
        }

        @Override
        public Optional<DataEntry<String, Integer>> getEntry(String key) {
            return Optional.ofNullable(entries.get(key));
        }

        @Override
        public void removeEntry(String key) {
            entries.remove(key);
        }

        @Override
        public Map<String, DataEntry<String, Integer>> getEntryMap() {
            return Collections.unmodifiableMap(entries);
        }

        @Override
        public void clear() {
            entries.clear();
        }
    }
}
