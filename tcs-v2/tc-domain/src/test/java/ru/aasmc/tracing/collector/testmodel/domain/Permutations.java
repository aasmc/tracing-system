package ru.aasmc.tracing.collector.testmodel.domain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Все порядки небольших списков — для проверки, что результат не зависит от порядка входа. */
public final class Permutations {

    private Permutations() {}

    public static <T> List<List<T>> allOrders(List<T> items) {
        List<List<T>> result = new ArrayList<>();
        permute(new ArrayList<>(items), 0, result);
        return result;
    }

    private static <T> void permute(List<T> items, int k, List<List<T>> result) {
        if (k == items.size()) {
            result.add(List.copyOf(items));
            return;
        }
        for (int i = k; i < items.size(); i++) {
            Collections.swap(items, k, i);
            permute(items, k + 1, result);
            Collections.swap(items, k, i);
        }
    }
}
