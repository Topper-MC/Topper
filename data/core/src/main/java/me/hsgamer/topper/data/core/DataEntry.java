package me.hsgamer.topper.data.core;

import java.util.function.UnaryOperator;

public interface DataEntry<K, V> {
    K getKey();

    V getValue();

    void setValue(UnaryOperator<V> operator);

    default void setValue(V value) {
        setValue(v -> value);
    }

    DataHolder<K, V> getHolder();
}
