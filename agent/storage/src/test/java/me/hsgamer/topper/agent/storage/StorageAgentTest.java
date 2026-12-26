package me.hsgamer.topper.agent.storage;

import me.hsgamer.topper.agent.core.AgentHolder;
import me.hsgamer.topper.agent.core.EntryEvent;
import me.hsgamer.topper.agent.core.HolderEvent;
import me.hsgamer.topper.agent.core.Notifier;
import me.hsgamer.topper.data.core.DataEntry;
import me.hsgamer.topper.storage.core.DataStorage;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public class StorageAgentTest {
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
        public DataEntry<UUID, Double> getOrCreateEntry(UUID key) {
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
