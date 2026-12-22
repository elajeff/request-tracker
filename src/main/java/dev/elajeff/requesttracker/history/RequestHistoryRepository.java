package dev.elajeff.requesttracker.history;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class RequestHistoryRepository {
    private static final RowMapper<RequestHistoryEntry> ROW_MAPPER = (row, number) -> new RequestHistoryEntry(
            row.getLong("id"), row.getString("field"), row.getString("old_value"), row.getString("new_value"),
            row.getTimestamp("changed_at").toInstant(), row.getString("actor_username"));

    private final JdbcTemplate jdbc;

    public RequestHistoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void recordChange(UUID requestId, HistoryField field, String oldValue, String newValue, UUID actorId,
            String actorUsername) {
        jdbc.update("""
                INSERT INTO request_history (request_id, field, old_value, new_value, actor_account_id, actor_username)
                VALUES (?, ?, ?, ?, ?, ?)
                """, requestId, field.name(), oldValue, newValue, actorId, actorUsername);
    }

    /** Adds a STAFF entry to each unresolved request assigned to this person. */
    public void recordStaffChange(UUID staffId, String staffLabel, String change, UUID actorId, String actorUsername) {
        jdbc.update("""
                INSERT INTO request_history (request_id, field, old_value, new_value, actor_account_id, actor_username)
                SELECT id, ?, ?, ?, ?, ? FROM service_requests WHERE assignee_id = ? AND status <> 'RESOLVED'
                """, HistoryField.STAFF.name(), staffLabel, change, actorId, actorUsername, staffId);
    }

    public List<RequestHistoryEntry> findPage(UUID requestId, Long beforeId, int limit) {
        return jdbc.query("""
                SELECT id, field, old_value, new_value, changed_at, actor_username
                FROM request_history WHERE request_id = ? AND (?::bigint IS NULL OR id < ?)
                ORDER BY id DESC LIMIT ?
                """, ROW_MAPPER, requestId, beforeId, beforeId, limit);
    }
}
