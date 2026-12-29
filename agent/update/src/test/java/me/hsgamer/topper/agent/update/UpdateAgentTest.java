package me.hsgamer.topper.agent.update;

import me.hsgamer.topper.agent.core.AgentHolder;
import me.hsgamer.topper.agent.core.EntryEvent;
import me.hsgamer.topper.agent.core.HolderEvent;
import me.hsgamer.topper.agent.core.Notifier;
import me.hsgamer.topper.data.core.DataEntry;
import me.hsgamer.topper.data.core.DataHolder;
import me.hsgamer.topper.value.core.ValueWrapper;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class UpdateAgentTest {
    @Test
    public void updateRunnableSurvivesEntryChangesBetweenRuns() {
        TestHolder holder = new TestHolder();
        Set<String> updated = new HashSet<>();
        UpdateAgent<String, Integer> agent = new UpdateAgent<>(holder, (key, callback) -> {
            updated.add(key);
            callback.accept(ValueWrapper.handled(1));
        });
        agent.bindTo(holder);
        holder.getOrCreateEntry("a");
        holder.getOrCreateEntry("b");

        Runnable update = agent.getUpdateRunnable(1);
        Runnable set = agent.getSetRunnable();
        update.run();
        set.run();

        holder.getOrCreateEntry("c");
        for (int i = 0; i < 10; i++) {
            update.run();
            set.run();
        }
        assertEquals(new HashSet<>(Arrays.asList("a", "b", "c")), updated);
        assertEquals(Integer.valueOf(1), holder.getEntry("a").orElseThrow(AssertionError::new).getValue());
        assertEquals(Integer.valueOf(1), holder.getEntry("c").orElseThrow(AssertionError::new).getValue());

        holder.removeEntry("b");
        for (int i = 0; i < 10; i++) {
            update.run();
            set.run();
        }
        assertTrue(holder.getEntry("b").isEmpty());
        assertEquals(Integer.valueOf(1), holder.getEntry("a").orElseThrow(AssertionError::new).getValue());
    }

    @Test
    public void updateRunnableKeepsProgressWhenEntriesKeepChanging() {
        TestHolder holder = new TestHolder();
        Set<String> updated = new HashSet<>();
        UpdateAgent<String, Integer> agent = new UpdateAgent<>(holder, (key, callback) -> {
            updated.add(key);
            callback.accept(ValueWrapper.handled(1));
        });
        agent.bindTo(holder);
        holder.getOrCreateEntry("a");
        holder.getOrCreateEntry("b");

        Runnable update = agent.getUpdateRunnable(1);
        Runnable set = agent.getSetRunnable();
        for (int i = 0; i < 6; i++) {
            holder.getOrCreateEntry("x" + i);
            update.run();
            set.run();
        }

        assertTrue(updated.contains("a"));
        assertTrue(updated.contains("b"));
    }

    @Test
    public void setRunnableHandlesEntryRemovalDuringRun() {
        TestHolder holder = new TestHolder();
        UpdateAgent<String, Integer> agent = new UpdateAgent<>(holder, (key, callback) ->
            callback.accept(ValueWrapper.handled(1)));
        agent.bindTo(holder);
        holder.getOrCreateEntry("a");
        holder.getOrCreateEntry("b");
        holder.getEntryNotifier().addListener(event -> {
            if (event.kind == EntryEvent.Kind.UPDATED) {
                holder.removeEntry("b");
            }
        });

        agent.getUpdateRunnable(5).run();
        agent.getSetRunnable().run();
        assertTrue(holder.getEntry("b").isEmpty());
        assertEquals(Integer.valueOf(1), holder.getEntry("a").orElseThrow(AssertionError::new).getValue());
    }

    private static final class TestHolder implements AgentHolder<String, Integer> {
        private final Map<String, DataEntry<String, Integer>> entries = new HashMap<>();
        private final Notifier<EntryEvent<String, Integer>> entryNotifier = new Notifier<>();
        private final Notifier<HolderEvent> holderNotifier = new Notifier<>();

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
            return entries.computeIfAbsent(key, k -> {
                TestEntry entry = new TestEntry(k, this, defaultValue == null ? getDefaultValue() : defaultValue);
                onCreate(entry);
                return entry;
            });
        }

        @Override
        public Optional<DataEntry<String, Integer>> getEntry(String key) {
            return Optional.ofNullable(entries.get(key));
        }

        @Override
        public void removeEntry(String key) {
            Optional.ofNullable(entries.remove(key)).ifPresent(this::onRemove);
        }

        @Override
        public Map<String, DataEntry<String, Integer>> getEntryMap() {
            return Collections.unmodifiableMap(entries);
        }

        @Override
        public void clear() {
            entries.values().forEach(this::onRemove);
            entries.clear();
        }
    }

    private static final class TestEntry implements DataEntry<String, Integer> {
        private final String key;
        private final TestHolder holder;
        private Integer value;

        private TestEntry(String key, TestHolder holder, Integer value) {
            this.key = key;
            this.holder = holder;
            this.value = value;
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
            Integer oldValue = value;
            Integer newValue = operator.apply(oldValue);
            value = newValue;
            if (!Objects.equals(oldValue, newValue)) {
                holder.onUpdate(this, oldValue, newValue);
            }
        }

        @Override
        public DataHolder<String, Integer> getHolder() {
            return holder;
        }
    }
}
