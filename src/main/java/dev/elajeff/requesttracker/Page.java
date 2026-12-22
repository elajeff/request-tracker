package dev.elajeff.requesttracker;

import java.util.List;
import java.util.function.Function;

public record Page<T>(List<T> items, String nextCursor) {
    /** Takes up to {@code limit + 1} rows. An extra row means there is a next page, which starts after the last item. */
    public static <T> Page<T> of(List<T> rows, int limit, Function<T, String> cursorAfter) {
        if (rows.size() <= limit) return new Page<>(rows, null);
        List<T> items = List.copyOf(rows.subList(0, limit));
        return new Page<>(items, cursorAfter.apply(items.getLast()));
    }
}
