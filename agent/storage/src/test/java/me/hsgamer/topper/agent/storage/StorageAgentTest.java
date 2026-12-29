package me.hsgamer.topper.agent.storage;

import me.hsgamer.topper.agent.core.AgentHolder;
import me.hsgamer.topper.agent.core.EntryEvent;
import me.hsgamer.topper.agent.core.HolderEvent;
import me.hsgamer.topper.agent.core.Notifier;
import me.hsgamer.topper.data.core.DataEntry;
import me.hsgamer.topper.data.core.DataHolder;
import me.hsgamer.topper.storage.core.DataStorage;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

public class StorageAgentTest {
    @Test
    public void loadOnCreateNotifiesOthersWithoutResaving() {
        FakeStorage storage = new FakeStorage();
        UUID id = UUID.randomUUID();
        storage.saved.put(id, 5.0);
        StorageAgent<UUID, Double> agent = new StorageAgent<>(storage);
        TestHolder holder = new TestHolder();
        agent.bindTo(holder, true, true);
        AtomicInteger updated = new AtomicInteger();
        holder.entryNotifier.addListener(e -> {
            if (e.kind == EntryEvent.Kind.UPDATED) {
                updated.incrementAndGet();
            }
        });

        DataEntry<UUID, Double> entry = holder.getOrCreateEntry(id);
        assertEquals(Double.valueOf(5.0), entry.getValue());
        assertEquals(1, updated.get());

        agent.run();
        assertEquals(0, storage.modifyCalls.get());
        assertEquals(Double.valueOf(5.0), storage.saved.get(id));
    }

    @Test
    public void reentrantUpdateDuringLoadIsNotSuppressed() {
        FakeStorage storage = new FakeStorage();
        UUID id = UUID.randomUUID();
        storage.saved.put(id, 5.0);
        StorageAgent<UUID, Double> agent = new StorageAgent<>(storage);
        agent.setRetryDelayMillis(0);
        TestHolder holder = new TestHolder();
        agent.bindTo(holder, true, true);
        AtomicInteger updates = new AtomicInteger();
        holder.entryNotifier.addListener(e -> {
            if (e.kind == EntryEvent.Kind.UPDATED && updates.incrementAndGet() == 1) {
                e.entry.setValue(9.0);
            }
        });

        DataEntry<UUID, Double> entry = holder.getOrCreateEntry(id);
        assertEquals(Double.valueOf(9.0), entry.getValue());
        agent.run();
        assertEquals(Double.valueOf(9.0), storage.saved.get(id));
    }

    @Test
    public void loadsValuesOnRegisterWhenNotLoadingOnCreate() {
        FakeStorage storage = new FakeStorage();
        UUID id = UUID.randomUUID();
        storage.saved.put(id, 7.0);
        StorageAgent<UUID, Double> agent = new StorageAgent<>(storage);
        TestHolder holder = new TestHolder();
        agent.bindTo(holder, false, true);
        AtomicInteger updated = new AtomicInteger();
        holder.entryNotifier.addListener(e -> {
            if (e.kind == EntryEvent.Kind.UPDATED) {
                updated.incrementAndGet();
            }
        });

        holder.register();
        DataEntry<UUID, Double> entry = holder.getEntry(id).orElseThrow();
        assertEquals(Double.valueOf(7.0), entry.getValue());
        assertEquals(0, updated.get());
    }

    @Test
    public void retainsFailedBatchAndRetries() {
        FakeStorage storage = new FakeStorage();
        StorageAgent<UUID, Double> agent = new StorageAgent<>(storage);
        agent.setRetryDelayMillis(0);
        UUID id = UUID.randomUUID();
        agent.scheduleValue(id, 1.0);

        storage.failCommit = true;
        agent.run();
        assertTrue(storage.saved.isEmpty());
        assertEquals(1, storage.lastBatchSize);
        assertTrue(storage.rolledBack);

        storage.failCommit = false;
        agent.run();
        assertEquals(1, storage.saved.size());
        assertEquals(Double.valueOf(1.0), storage.saved.get(id));
    }

    @Test
    public void doesNotGrowPendingBatchBeyondLimit() {
        FakeStorage storage = new FakeStorage();
        StorageAgent<UUID, Double> agent = new StorageAgent<>(storage);
        agent.setRetryDelayMillis(0);
        agent.setMaxEntryPerCall(2);
        for (int i = 0; i < 3; i++) {
            agent.scheduleValue(UUID.randomUUID(), (double) i);
        }

        storage.failCommit = true;
        agent.run();
        assertEquals(2, storage.lastBatchSize);
        agent.run();
        assertEquals(2, storage.lastBatchSize);

        storage.failCommit = false;
        agent.run();
        assertEquals(2, storage.saved.size());
        agent.run();
        assertEquals(3, storage.saved.size());
    }

    @Test
    public void commitFailureKeepsData() {
        FakeStorage storage = new FakeStorage();
        StorageAgent<UUID, Double> agent = new StorageAgent<>(storage);
        agent.setRetryDelayMillis(0);
        UUID id = UUID.randomUUID();
        agent.scheduleValue(id, 42.0);

        storage.failCommit = true;
        agent.run();
        assertTrue(storage.saved.isEmpty());

        storage.failCommit = false;
        agent.run();
        assertEquals(Double.valueOf(42.0), storage.saved.get(id));
    }

    @Test
    public void backsOffAfterFailure() {
        FakeStorage storage = new FakeStorage();
        StorageAgent<UUID, Double> agent = new StorageAgent<>(storage);
        agent.scheduleValue(UUID.randomUUID(), 1.0);

        storage.failCommit = true;
        agent.run();
        assertEquals(1, storage.modifyCalls.get());

        agent.run();
        assertEquals(1, storage.modifyCalls.get());
    }

    @Test
    public void skipsNonUrgentSaveWhileAnotherSaveIsRunning() throws Exception {
        FakeStorage storage = new FakeStorage();
        CountDownLatch commitStarted = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        storage.onCommitEntered = commitStarted;
        storage.onCommitRelease = releaseCommit;

        StorageAgent<UUID, Double> agent = new StorageAgent<>(storage);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        agent.scheduleValue(first, 1.0);

        Thread worker = new Thread(agent);
        worker.start();
        Thread nonUrgent = null;
        try {
            assertTrue(commitStarted.await(5, TimeUnit.SECONDS));
            agent.scheduleValue(second, 2.0);

            nonUrgent = new Thread(agent);
            nonUrgent.start();
            nonUrgent.join(1000);
            assertFalse(nonUrgent.isAlive(), "non-urgent save should not block while another save is active");
            assertEquals(1, storage.modifyCalls.get());

            releaseCommit.countDown();
            worker.join(5000);
            assertFalse(worker.isAlive());
        } finally {
            releaseCommit.countDown();
            worker.join(5000);
            if (nonUrgent != null) {
                nonUrgent.join(5000);
            }
        }

        assertEquals(Double.valueOf(1.0), storage.saved.get(first));
        assertNull(storage.saved.get(second));

        agent.run();
        assertEquals(Double.valueOf(2.0), storage.saved.get(second));
        assertEquals(2, storage.modifyCalls.get());
    }

    @Test
    public void urgentSaveWaitsForRunningSave() throws Exception {
        FakeStorage storage = new FakeStorage();
        CountDownLatch commitStarted = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        storage.onCommitEntered = commitStarted;
        storage.onCommitRelease = releaseCommit;

        StorageAgent<UUID, Double> agent = new StorageAgent<>(storage);
        FakeHolder holder = new FakeHolder();
        agent.bindTo(holder);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        agent.scheduleValue(first, 1.0);

        Thread worker = new Thread(agent);
        worker.start();
        Thread urgent = new Thread(holder::unregister);
        try {
            assertTrue(commitStarted.await(5, TimeUnit.SECONDS));
            agent.scheduleValue(second, 2.0);
            urgent.start();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (urgent.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertEquals(Thread.State.BLOCKED, urgent.getState(), "urgent save should wait for the running save");
            assertEquals(1, storage.modifyCalls.get());

            releaseCommit.countDown();
            worker.join(5000);
            urgent.join(5000);
            assertFalse(worker.isAlive());
            assertFalse(urgent.isAlive());
        } finally {
            releaseCommit.countDown();
            worker.join(5000);
            urgent.join(5000);
        }

        assertEquals(Double.valueOf(1.0), storage.saved.get(first));
        assertEquals(Double.valueOf(2.0), storage.saved.get(second));
        assertEquals(2, storage.modifyCalls.get());
    }

    @Test
    public void concurrentSchedulingDoesNotLoseUpdates() throws Exception {
        FakeStorage storage = new FakeStorage();
        StorageAgent<UUID, Double> agent = new StorageAgent<>(storage);
        agent.setRetryDelayMillis(0);
        agent.setMaxEntryPerCall(0);
        int count = 2000;
        List<UUID> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ids.add(UUID.randomUUID());
        }

        Thread scheduler = new Thread(() -> {
            for (int i = 0; i < count; i++) {
                agent.scheduleValue(ids.get(i), (double) i);
            }
        });
        Thread saver = new Thread(() -> {
            while (scheduler.isAlive()) {
                agent.run();
            }
        });
        scheduler.start();
        saver.start();
        scheduler.join(5000);
        saver.join(5000);
        assertFalse(scheduler.isAlive());
        assertFalse(saver.isAlive());

        agent.run();
        assertEquals(count, storage.saved.size());
    }

    private static final class FakeHolder implements AgentHolder<UUID, Double> {
        private final Notifier<EntryEvent<UUID, Double>> entryNotifier = new Notifier<>();
        private final Notifier<HolderEvent> holderNotifier = new Notifier<>();

        @Override
        public Notifier<EntryEvent<UUID, Double>> getEntryNotifier() {
            return entryNotifier;
        }

        @Override
        public Notifier<HolderEvent> getHolderNotifier() {
            return holderNotifier;
        }

        @Override
        public Double getDefaultValue() {
            return null;
        }

        @Override
        public DataEntry<UUID, Double> getOrCreateEntry(UUID key, Double defaultValue) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<DataEntry<UUID, Double>> getEntry(UUID key) {
            return Optional.empty();
        }

        @Override
        public void removeEntry(UUID key) {
        }

        @Override
        public Map<UUID, DataEntry<UUID, Double>> getEntryMap() {
            return Collections.emptyMap();
        }

        @Override
        public void clear() {
        }
    }

    private static final class TestHolder implements AgentHolder<UUID, Double> {
        private final Notifier<EntryEvent<UUID, Double>> entryNotifier = new Notifier<>();
        private final Notifier<HolderEvent> holderNotifier = new Notifier<>();
        private final Map<UUID, DataEntry<UUID, Double>> entries = new ConcurrentHashMap<>();

        @Override
        public Notifier<EntryEvent<UUID, Double>> getEntryNotifier() {
            return entryNotifier;
        }

        @Override
        public Notifier<HolderEvent> getHolderNotifier() {
            return holderNotifier;
        }

        @Override
        public Double getDefaultValue() {
            return null;
        }

        @Override
        public DataEntry<UUID, Double> getOrCreateEntry(UUID key, Double defaultValue) {
            return entries.computeIfAbsent(key, k -> {
                TestEntry entry = new TestEntry(k, this, defaultValue == null ? getDefaultValue() : defaultValue);
                onCreate(entry);
                return entry;
            });
        }

        @Override
        public Optional<DataEntry<UUID, Double>> getEntry(UUID key) {
            return Optional.ofNullable(entries.get(key));
        }

        @Override
        public void removeEntry(UUID key) {
            Optional.ofNullable(entries.remove(key)).ifPresent(this::onRemove);
        }

        @Override
        public Map<UUID, DataEntry<UUID, Double>> getEntryMap() {
            return Collections.unmodifiableMap(entries);
        }

        @Override
        public void clear() {
            entries.clear();
        }
    }

    private static final class TestEntry implements DataEntry<UUID, Double> {
        private final UUID key;
        private final TestHolder holder;
        private Double value;

        private TestEntry(UUID key, TestHolder holder, Double value) {
            this.key = key;
            this.holder = holder;
            this.value = value;
        }

        @Override
        public UUID getKey() {
            return key;
        }

        @Override
        public Double getValue() {
            return value;
        }

        @Override
        public void setValue(UnaryOperator<Double> operator) {
            Double oldValue = value;
            Double newValue = operator.apply(oldValue);
            if (newValue == null) {
                newValue = holder.getDefaultValue();
            }
            value = newValue;
            if (!Objects.equals(oldValue, newValue)) {
                holder.onUpdate(this, oldValue, newValue);
            }
        }

        @Override
        public DataHolder<UUID, Double> getHolder() {
            return holder;
        }
    }

    private static final class FakeStorage implements DataStorage<UUID, Double> {
        final Map<UUID, Double> saved = new HashMap<>();
        final AtomicInteger modifyCalls = new AtomicInteger();
        volatile boolean failCommit = false;
        volatile boolean rolledBack = false;
        volatile int lastBatchSize = -1;
        volatile CountDownLatch onCommitEntered;
        volatile CountDownLatch onCommitRelease;

        @Override
        public Map<UUID, Double> load() {
            return new HashMap<>(saved);
        }

        @Override
        public Optional<Double> load(UUID key) {
            return Optional.ofNullable(saved.get(key));
        }

        @Override
        public Optional<Modifier<UUID, Double>> modify() {
            modifyCalls.incrementAndGet();
            return Optional.of(new Modifier<UUID, Double>() {
                private final Map<UUID, Double> pending = new HashMap<>();

                @Override
                public void save(Map<UUID, Double> map) {
                    lastBatchSize = map.size();
                    pending.putAll(map);
                }

                @Override
                public void remove(Collection<UUID> keys) {
                    pending.keySet().removeAll(keys);
                }

                @Override
                public void commit() {
                    CountDownLatch entered = onCommitEntered;
                    if (entered != null) {
                        entered.countDown();
                    }
                    CountDownLatch release = onCommitRelease;
                    if (release != null) {
                        try {
                            release.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(e);
                        }
                    }
                    if (failCommit) {
                        throw new IllegalStateException("commit failed");
                    }
                    saved.putAll(pending);
                }

                @Override
                public void rollback() {
                    rolledBack = true;
                }
            });
        }
    }
}
