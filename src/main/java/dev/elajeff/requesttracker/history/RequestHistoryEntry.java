package dev.elajeff.requesttracker.history;

import java.time.Instant;

/** {@code field} is text, so an older backend can still read a field added later during a rollout. */
public record RequestHistoryEntry(
        long id, String field, String oldValue, String newValue, Instant changedAt, String actorUsername) {
}
