package me.hsgamer.topper.template.filterevaluator;

import java.util.*;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

public class FilterEvaluator<K> {
    private final Map<String, Set<BiFunction<K, String, State>>> filters = new HashMap<>();

    public Runnable addFilter(BiFunction<K, String, State> filter, String... types) {
        Set<String> normalizedTypes = Arrays.stream(types)
                .map(type -> type.trim().toLowerCase(Locale.ROOT))
                .filter(type -> !type.isEmpty())
                .collect(Collectors.toSet());
        for (String type : normalizedTypes) {
            filters.computeIfAbsent(type, key -> new HashSet<>()).add(filter);
        }
        return () -> {
            for (String type : normalizedTypes) {
                Set<BiFunction<K, String, State>> typeFilters = filters.get(type);
                if (typeFilters != null) {
                    typeFilters.remove(filter);
                    if (typeFilters.isEmpty()) {
                        filters.remove(type);
                    }
                }
            }
        };
    }

    public void clear() {
        filters.clear();
    }

    public Filter compile(String rawFilter) {
        if (rawFilter == null) {
            return null;
        }
        String filter = rawFilter.trim();
        if (filter.isEmpty()) {
            return null;
        }

        String type = null;
        String value = filter;
        int separator = filter.indexOf(':');
        if (separator > 0) {
            String candidateType = filter.substring(0, separator).trim().toLowerCase(Locale.ROOT);
            if (filters.containsKey(candidateType)) {
                type = candidateType;
                value = filter.substring(separator + 1).trim();
            }
        } else {
            String candidateType = filter.toLowerCase(Locale.ROOT);
            if (filters.containsKey(candidateType)) {
                type = candidateType;
                value = "";
            }
        }
        return new Filter(type, value);
    }

    public State apply(K key, Filter filter) {
        if (filter == null) {
            return State.UNKNOWN;
        }

        Set<BiFunction<K, String, State>> typeFilters = filters.get(filter.type);
        if (typeFilters == null || typeFilters.isEmpty()) {
            return State.UNKNOWN;
        }

        boolean hasFalse = false;
        boolean hasTrue = false;
        for (BiFunction<K, String, State> check : typeFilters) {
            State state = check.apply(key, filter.value);
            if (state == State.TRUE) {
                hasTrue = true;
            } else if (state == State.FALSE) {
                hasFalse = true;
            }
        }
        return hasTrue ? State.TRUE : (hasFalse ? State.FALSE : State.UNKNOWN);
    }

    public State applyAll(K key, Collection<Filter> filters) {
        boolean hasFalse = false;
        boolean hasTrue = false;
        for (Filter filter : filters) {
            State state = apply(key, filter);
            if (state == State.TRUE) {
                hasTrue = true;
            } else if (state == State.FALSE) {
                hasFalse = true;
            }
        }
        return hasTrue ? State.TRUE : (hasFalse ? State.FALSE : State.UNKNOWN);
    }

    public static final class Filter {
        private final String type;
        private final String value;

        private Filter(String type, String value) {
            this.type = type;
            this.value = value;
        }
    }

    public enum State {
        TRUE,
        FALSE,
        UNKNOWN
    }
}
