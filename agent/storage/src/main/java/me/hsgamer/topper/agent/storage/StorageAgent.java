package me.hsgamer.topper.agent.storage;

import me.hsgamer.topper.agent.core.AgentHolder;
import me.hsgamer.topper.storage.core.DataStorage;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

public class StorageAgent<K, V> implements Runnable {
    private static final Logger LOGGER = Logger.getLogger(StorageAgent.class.getSimpleName());

    private final DataStorage<K, V> storage;
    private final Object storeMonitor = new Object();
    private final Map<K, ValueWrapper<V>> storeMap = new HashMap<>();
    private final AtomicReference<Map<K, ValueWrapper<V>>> savingMap = new AtomicReference<>();
    private final AtomicReference<SaveToken> saveLock = new AtomicReference<>(null);
    private final ThreadLocal<Map<K, V>> loadingValues = new ThreadLocal<>();
    private int maxEntryPerCall = 10;
    private long nextAttemptAt = 0L;
    private long retryDelayMillis = 5_000L;
    private boolean failureLogged = false;

    public StorageAgent(DataStorage<K, V> storage) {
        this.storage = storage;
    }

    public void bindTo(AgentHolder<K, V> holder, boolean loadOnCreate, boolean scheduleOnEntryRemove) {
        holder.getEntryNotifier().addListener(e -> {
            switch (e.kind) {
                case CREATED:
                    if (loadOnCreate) {
                        storage.load(e.entry.getKey()).ifPresent(value -> {
                            V previous = beginLoad(e.entry.getKey(), value);
                            try {
                                e.entry.setValue(value);
                            } finally {
                                endLoad(e.entry.getKey(), value, previous);
                            }
                        });
                    }
                    break;
                case UPDATED:
                    Map<K, V> loadingMap = loadingValues.get();
                    if (loadingMap == null || !Objects.equals(loadingMap.get(e.entry.getKey()), e.newValue)) {
                        scheduleValue(e.entry.getKey(), Objects.equals(e.newValue, e.entry.getHolder().getDefaultValue()) ? null : e.newValue);
                    }
                    break;
                case REMOVED:
                    if (scheduleOnEntryRemove) {
                        scheduleValue(e.entry.getKey(), null);
                    }
                    break;
                default:
                    break;
            }
        });
        holder.getHolderNotifier().addListener(e -> {
            switch (e) {
                case REGISTERED:
                    storage.onRegister();
                    if (!loadOnCreate) {
                        try {
                            storage.load().forEach(holder::getOrCreateEntry);
                        } catch (Exception ex) {
                            LOGGER.log(Level.SEVERE, "Failed to load entries", ex);
                        }
                    }
                    break;
                case BEFORE_UNREGISTER:
                    save(true);
                    break;
                case UNREGISTERED:
                    storage.onUnregister();
                    break;
                default:
                    break;
            }
        });
    }

    public void bindTo(AgentHolder<K, V> holder) {
        bindTo(holder, false, true);
    }

    private V beginLoad(K key, V value) {
        Map<K, V> map = loadingValues.get();
        if (map == null) {
            map = new HashMap<>();
            loadingValues.set(map);
        }
        return map.put(key, value);
    }

    private void endLoad(K key, V value, V previous) {
        Map<K, V> map = loadingValues.get();
        if (map == null) {
            return;
        }
        if (previous != null) {
            map.put(key, previous);
        } else if (Objects.equals(map.get(key), value)) {
            map.remove(key);
        }
    }

    private void save(boolean urgent) {
        if (!urgent) {
            SaveToken token = new SaveToken(false);
            if (!saveLock.compareAndSet(null, token)) {
                return;
            }
            synchronized (token.monitor) {
                try {
                    if (token.cancelled) {
                        return;
                    }
                    token.started = true;
                    saveInternal(false);
                } finally {
                    saveLock.compareAndSet(token, null);
                }
            }
            return;
        }

        while (true) {
            SaveToken owner = saveLock.get();
            if (owner != null) {
                synchronized (owner.monitor) {
                    if (!owner.urgent && !owner.started) {
                        owner.cancelled = true;
                        saveLock.compareAndSet(owner, null);
                    }
                }
                continue;
            }

            SaveToken token = new SaveToken(true);
            if (saveLock.compareAndSet(null, token)) {
                synchronized (token.monitor) {
                    try {
                        token.started = true;
                        saveInternal(true);
                    } finally {
                        saveLock.compareAndSet(token, null);
                    }
                }
                return;
            }
        }
    }

    private void saveInternal(boolean urgent) {
        if (!urgent && System.currentTimeMillis() < nextAttemptAt) {
            return;
        }

        Map<K, ValueWrapper<V>> map = savingMap.get();
        if (map == null) {
            map = new HashMap<>();
            savingMap.set(map);
        }

        synchronized (storeMonitor) {
            Iterator<Map.Entry<K, ValueWrapper<V>>> iterator = storeMap.entrySet().iterator();
            while (iterator.hasNext() && (urgent || maxEntryPerCall <= 0 || map.size() < maxEntryPerCall)) {
                Map.Entry<K, ValueWrapper<V>> entry = iterator.next();
                map.put(entry.getKey(), entry.getValue());
                iterator.remove();
            }
        }

        if (map.isEmpty()) {
            savingMap.set(null);
            onSuccess();
            return;
        }

        Set<K> removeKeys = new HashSet<>();
        Map<K, V> finalMap = new HashMap<>(map.size());
        for (Map.Entry<K, ValueWrapper<V>> entry : map.entrySet()) {
            V value = entry.getValue().value;
            if (value == null) {
                removeKeys.add(entry.getKey());
            } else {
                finalMap.put(entry.getKey(), value);
            }
        }


        Optional<DataStorage.Modifier<K, V>> optionalModifier = storage.modify();
        if (!optionalModifier.isPresent()) {
            onFailure(null);
            return;
        }

        DataStorage.Modifier<K, V> modifier = optionalModifier.get();
        try {
            modifier.save(finalMap);
            if (!removeKeys.isEmpty()) {
                modifier.remove(removeKeys);
            }
            modifier.commit();
            savingMap.set(null);
            onSuccess();
        } catch (Throwable t) {
            onFailure(t);
            modifier.rollback();
        }
    }

    protected void scheduleValue(K key, @Nullable V value) {
        synchronized (storeMonitor) {
            storeMap.put(key, new ValueWrapper<>(value));
        }
    }

    private void onFailure(@Nullable Throwable t) {
        nextAttemptAt = System.currentTimeMillis() + retryDelayMillis;
        if (t != null) {
            LOGGER.log(failureLogged ? Level.FINE : Level.SEVERE, "Failed to save entries", t);
            failureLogged = true;
        }
    }

    private void onSuccess() {
        nextAttemptAt = 0L;
        failureLogged = false;
    }

    @Override
    public void run() {
        save(false);
    }

    public DataStorage<K, V> getStorage() {
        return storage;
    }

    public void setMaxEntryPerCall(int taskSaveEntryPerTick) {
        this.maxEntryPerCall = taskSaveEntryPerTick;
    }

    public void setRetryDelayMillis(long retryDelayMillis) {
        this.retryDelayMillis = retryDelayMillis;
    }

    private static final class ValueWrapper<V> {
        private final @Nullable V value;

        private ValueWrapper(@Nullable V value) {
            this.value = value;
        }
    }

    private static final class SaveToken {
        private final Object monitor = new Object();
        private final boolean urgent;
        private boolean started;
        private boolean cancelled;

        private SaveToken(boolean urgent) {
            this.urgent = urgent;
        }
    }
}
