package me.hsgamer.topper.agent.update;

import me.hsgamer.topper.agent.core.AgentHolder;
import me.hsgamer.topper.data.core.DataEntry;
import me.hsgamer.topper.data.core.DataHolder;
import me.hsgamer.topper.value.core.ValueWrapper;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

public class UpdateAgent<K, V> {
    private static final int IDLE = 0;
    private static final int UPDATING = 1;
    private static final int RESULT = 2;
    private static final int RESET = 3;

    private final DataHolder<K, V> holder;
    private final BiConsumer<K, Consumer<ValueWrapper<V>>> updateConsumer;

    private final Map<K, EntryState<K, V>> map = new ConcurrentHashMap<>();
    private final EntryOrder<K, V> order = new EntryOrder<>();

    private Function<K, FilterResult> filter = null;
    private BiFunction<K, ValueWrapper<V>, ValueWrapper<V>> errorHandler = null;
    private int maxSkips = 1;

    public UpdateAgent(DataHolder<K, V> holder, BiConsumer<K, Consumer<ValueWrapper<V>>> updateConsumer) {
        this.holder = holder;
        this.updateConsumer = updateConsumer;
    }

    public void setFilter(Function<K, FilterResult> filter) {
        this.filter = filter;
    }

    public void setErrorHandler(BiFunction<K, ValueWrapper<V>, ValueWrapper<V>> errorHandler) {
        this.errorHandler = errorHandler;
    }

    public void setErrorHandler(BiConsumer<K, ValueWrapper<V>> errorHandler) {
        setErrorHandler((k, v) -> {
            errorHandler.accept(k, v);
            return v;
        });
    }

    public void setMaxSkips(int maxSkips) {
        this.maxSkips = maxSkips;
    }

    private void setValue(EntryState<K, V> state, V value) {
        Optional<DataEntry<K, V>> optionalEntry = holder.getEntry(state.key);
        if (!optionalEntry.isPresent()) {
            state.removed = true;
            return;
        }
        optionalEntry.get().setValue(value);
    }

    private void applyResult(EntryState<K, V> state, ValueWrapper<V> valueWrapper) {
        if (errorHandler != null && valueWrapper.state == ValueWrapper.State.ERROR) {
            valueWrapper = errorHandler.apply(state.key, valueWrapper);
        }
        if (valueWrapper.state == ValueWrapper.State.HANDLED) {
            setValue(state, valueWrapper.value);
        } else {
            state.skips.set(maxSkips);
        }
    }

    public Runnable getUpdateRunnable(int maxEntryPerCall) {
        return new Runnable() {
            private final ThreadLocal<EntryOrder.Cursor<K, V>> cursorRef = ThreadLocal.withInitial(order::newCursor);

            @Override
            public void run() {
                if (map.isEmpty()) {
                    return;
                }
                EntryOrder.Cursor<K, V> cursor = cursorRef.get();
                int count = 0;
                EntryState<K, V> state = order.next(cursor, true);
                while (state != null && count < maxEntryPerCall) {
                    if (state.skips.get() == 0) {
                        boolean shouldUpdate = true;
                        if (filter != null) {
                            switch (filter.apply(state.key)) {
                                case SKIP:
                                    state.skips.set(maxSkips);
                                    shouldUpdate = false;
                                    break;
                                case RESET:
                                    state.status.compareAndSet(IDLE, RESET);
                                    shouldUpdate = false;
                                    break;
                                default:
                                    // Do nothing, continue to update
                                    break;
                            }
                        }

                        if (shouldUpdate && !state.removed && state.status.compareAndSet(IDLE, UPDATING)) {
                            updateConsumer.accept(state.key, state);
                            count++;
                        }
                    }
                    if (count >= maxEntryPerCall) {
                        break;
                    }
                    state = order.next(cursor, false);
                }
            }
        };
    }

    public Runnable getSetRunnable() {
        return () -> {
            EntryState<K, V> state = order.first();
            while (state != null) {
                EntryState<K, V> next = order.nextEntry(state);
                if (!state.removed) {
                    int status = state.status.get();
                    if (status == RESULT) {
                        if (state.status.compareAndSet(RESULT, IDLE)) {
                            ValueWrapper<V> valueWrapper = state.result.getAndSet(null);
                            if (valueWrapper != null) {
                                applyResult(state, valueWrapper);
                            }
                        }
                    } else if (status == RESET) {
                        if (state.status.compareAndSet(RESET, IDLE)) {
                            setValue(state, null);
                            state.skips.set(maxSkips);
                        }
                    } else if (status == IDLE && state.skips.get() > 0) {
                        state.skips.getAndUpdate(skips -> skips > 0 ? skips - 1 : 0);
                    }
                }
                state = next;
            }
        };
    }

    public void bindTo(AgentHolder<K, V> holder) {
        holder.getEntryNotifier().addListener(e -> {
            switch (e.kind) {
                case CREATED:
                    EntryState<K, V> state = new EntryState<>(e.entry.getKey());
                    EntryState<K, V> oldState = map.put(state.key, state);
                    if (oldState != null) {
                        oldState.removed = true;
                        order.remove(oldState);
                    }
                    order.add(state);
                    break;
                case REMOVED:
                    EntryState<K, V> removedState = map.remove(e.entry.getKey());
                    if (removedState != null) {
                        removedState.removed = true;
                        order.remove(removedState);
                    }
                    break;
                default:
                    break;
            }
        });
    }

    public enum FilterResult {
        SKIP,
        RESET,
        CONTINUE
    }

    private static final class EntryOrder<K, V> {
        private final Object lock = new Object();
        private EntryState<K, V> head;
        private EntryState<K, V> tail;

        Cursor<K, V> newCursor() {
            return new Cursor<>();
        }

        EntryState<K, V> first() {
            synchronized (lock) {
                return head;
            }
        }

        EntryState<K, V> nextEntry(EntryState<K, V> state) {
            synchronized (lock) {
                return state != null ? state.next : null;
            }
        }

        EntryState<K, V> next(Cursor<K, V> cursor, boolean start) {
            synchronized (lock) {
                EntryState<K, V> state = cursor.next;
                if (state == null) {
                    if (!start) {
                        return null;
                    }
                    state = head;
                }
                while (state != null && state.removed) {
                    state = state.next;
                }
                cursor.next = state != null ? state.next : null;
                return state;
            }
        }

        void add(EntryState<K, V> state) {
            synchronized (lock) {
                state.prev = tail;
                state.next = null;
                if (tail != null) {
                    tail.next = state;
                } else {
                    head = state;
                }
                tail = state;
                state.linked = true;
            }
        }

        void remove(EntryState<K, V> state) {
            synchronized (lock) {
                if (!state.linked) {
                    return;
                }
                EntryState<K, V> prev = state.prev;
                EntryState<K, V> next = state.next;
                if (prev != null) {
                    prev.next = next;
                } else if (head == state) {
                    head = next;
                }
                if (next != null) {
                    next.prev = prev;
                } else if (tail == state) {
                    tail = prev;
                }
                state.prev = null;
                state.linked = false;
            }
        }

        static final class Cursor<K, V> {
            private EntryState<K, V> next;
        }
    }

    private static final class EntryState<K, V> implements Consumer<ValueWrapper<V>> {
        private final K key;
        private final AtomicInteger status = new AtomicInteger(IDLE);
        private final AtomicReference<ValueWrapper<V>> result = new AtomicReference<>();
        private final AtomicInteger skips = new AtomicInteger();
        private volatile boolean removed;
        private EntryState<K, V> prev;
        private EntryState<K, V> next;
        private boolean linked;

        private EntryState(K key) {
            this.key = key;
        }

        @Override
        public void accept(ValueWrapper<V> valueWrapper) {
            result.set(valueWrapper);
            status.set(RESULT);
        }
    }
}
