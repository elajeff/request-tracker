package dev.elajeff.requesttracker.requests;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class ServiceRequestRepository {
    private static final RowMapper<ServiceRequest> ROW_MAPPER = (row, number) -> {
        Timestamp firstResponseAt = row.getTimestamp("first_response_at");
        return new ServiceRequest(
                row.getObject("id", UUID.class), row.getString("title"), row.getString("description"),
                ServiceRequestStatus.valueOf(row.getString("status")),
                ServiceRequestPriority.valueOf(row.getString("priority")),
                row.getTimestamp("created_at").toInstant(), row.getTimestamp("respond_by").toInstant(),
                firstResponseAt == null ? null : firstResponseAt.toInstant(), row.getBoolean("urgent"),
                row.getString("assignee"),
                row.getObject("assignee_id", UUID.class), row.getObject("assignee_active", Boolean.class),
                row.getString("requester"));
    };

    private static final RowMapper<RequestHistoryEntry> HISTORY_ROW_MAPPER = (row, number) -> new RequestHistoryEntry(
            row.getLong("id"), row.getString("field"), row.getString("old_value"), row.getString("new_value"),
            row.getTimestamp("changed_at").toInstant(), row.getString("actor_username"));

    private static final RowMapper<RequestComment> COMMENT_ROW_MAPPER = (row, number) -> new RequestComment(
            row.getLong("id"), row.getString("body"), row.getTimestamp("created_at").toInstant(),
            row.getString("author_username"));

    private static final String SELECT_REQUEST = """
            SELECT r.id, r.title, r.description, r.status, r.priority, r.created_at, r.respond_by, r.first_response_at,
                r.urgent, r.assignee_id, s.name AS assignee, s.active AS assignee_active,
                a.username AS requester
            FROM service_requests r LEFT JOIN support_staff s ON s.id = r.assignee_id
                LEFT JOIN login_accounts a ON a.id = r.owner_id
            """;

    private final JdbcTemplate jdbc;

    public ServiceRequestRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public ServiceRequest create(String title, String description, ServiceRequestPriority priority, UUID ownerId) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO service_requests (id, title, description, status, priority, owner_id)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, title, description, ServiceRequestStatus.NEW.name(), priority.name(), ownerId);
        return findById(id, null).orElseThrow();
    }

    public void updateDetails(UUID id, String title, String description) {
        jdbc.update("UPDATE service_requests SET title = ?, description = ? WHERE id = ?",
                title, description, id);
    }

    public void updateStatus(UUID id, ServiceRequestStatus status) {
        jdbc.update("UPDATE service_requests SET status = ? WHERE id = ?", status.name(), id);
    }

    public void updatePriority(UUID id, ServiceRequestPriority priority) {
        jdbc.update("UPDATE service_requests SET priority = ? WHERE id = ?", priority.name(), id);
    }

    /** Sets the first response time once; later calls change nothing. */
    public void recordFirstResponse(UUID id) {
        jdbc.update("UPDATE service_requests SET first_response_at = now() WHERE id = ? AND first_response_at IS NULL", id);
    }

    /**
     * Requests past their respond-by time without a first response, locked until commit. Status is checked too
     * because backends from before V10 don't set first_response_at. The longest overdue come first.
     */
    public List<ServiceRequest> findOverdueForUpdate(int limit) {
        return jdbc.query(SELECT_REQUEST + """
                WHERE r.status = 'NEW' AND r.first_response_at IS NULL AND r.respond_by < now() AND NOT r.urgent
                ORDER BY r.respond_by LIMIT ? FOR UPDATE OF r SKIP LOCKED
                """, ROW_MAPPER, limit);
    }

    public void markUrgent(UUID id) {
        jdbc.update("UPDATE service_requests SET urgent = TRUE WHERE id = ?", id);
    }

    public int countUrgent() {
        return jdbc.queryForObject("SELECT count(*) FROM service_requests WHERE urgent", Integer.class);
    }

    public void updateAssignment(UUID id, UUID staffId) {
        jdbc.update("UPDATE service_requests SET assignee_id = ? WHERE id = ?", staffId, id);
    }

    /** Urgent requests first, then the rest, each newest first. */
    public List<ServiceRequest> findPage(String query, UUID staffId, boolean unassigned, ServiceRequestStatus status,
            boolean urgentOnly, QueueCursor after, int limit, UUID ownerId) {
        // Looked up first: with a subquery here Postgres walks the queue order index, which is slow for rare terms.
        List<UUID> namedStaff = jdbc.queryForList(
                "SELECT id FROM support_staff WHERE strpos(lower(name), lower(?)) > 0", UUID.class, query);
        // The left side of LIKE is the expression in service_requests_search_idx.
        String sql = SELECT_REQUEST + """
                WHERE (lower(r.title || ' ' || r.description || ' ' || r.id::text) LIKE lower(?)
                    OR r.assignee_id = ANY (?))
                """;
        List<Object> parameters = new ArrayList<>();
        parameters.add("%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        parameters.add(namedStaff.toArray(UUID[]::new));
        if (ownerId != null) {
            sql += " AND r.owner_id = ?";
            parameters.add(ownerId);
        }
        if (staffId != null) {
            sql += " AND r.assignee_id = ?";
            parameters.add(staffId);
        } else if (unassigned) {
            sql += " AND r.assignee_id IS NULL";
        }
        if (status != null) {
            sql += " AND r.status = ?";
            parameters.add(status.name());
        }
        // A cursor among the other requests is already past every urgent one.
        List<Boolean> sections = new ArrayList<>();
        if (after == null || after.urgent()) sections.add(true);
        if (!urgentOnly) sections.add(false);
        if (sections.isEmpty()) return List.of();
        // Each section is selected on its own so that it can walk an index in queue order.
        List<String> selects = new ArrayList<>();
        List<Object> pageParameters = new ArrayList<>();
        for (boolean urgent : sections) {
            String select = sql + (urgent ? " AND r.urgent" : " AND NOT r.urgent");
            pageParameters.addAll(parameters);
            if (after != null && after.urgent() == urgent) {
                select += " AND (r.created_at, r.id) < (?, ?)";
                pageParameters.add(Timestamp.from(after.createdAt()));
                pageParameters.add(after.id());
            }
            selects.add("(" + select + " ORDER BY r.created_at DESC, r.id DESC LIMIT ?)");
            pageParameters.add(limit);
        }
        pageParameters.add(limit);
        return jdbc.query("SELECT * FROM (" + String.join(" UNION ALL ", selects)
                + ") page ORDER BY urgent DESC, created_at DESC, id DESC LIMIT ?", ROW_MAPPER, pageParameters.toArray());
    }

    public RequestQueuePage.Counts counts(UUID ownerId) {
        return jdbc.queryForObject("""
                SELECT count(*) AS total,
                    count(*) FILTER (WHERE status = 'NEW') AS new_count,
                    count(*) FILTER (WHERE status = 'IN_PROGRESS') AS in_progress_count,
                    count(*) FILTER (WHERE status = 'RESOLVED') AS resolved_count
                FROM service_requests WHERE (?::uuid IS NULL OR owner_id = ?)
                """, (row, number) -> new RequestQueuePage.Counts(row.getLong("total"), row.getLong("new_count"),
                        row.getLong("in_progress_count"), row.getLong("resolved_count")), ownerId, ownerId);
    }

    public Optional<ServiceRequest> findById(UUID id, UUID ownerId) {
        return jdbc.query(SELECT_REQUEST + " WHERE r.id = ? AND (?::uuid IS NULL OR r.owner_id = ?)",
                ROW_MAPPER, id, ownerId, ownerId).stream().findFirst();
    }

    public Optional<ServiceRequest> findByIdForUpdate(UUID id, UUID ownerId) {
        // Lock before reading: a joined query that waits for the lock returns the new assignee_id with the old staff row.
        jdbc.queryForList("SELECT id FROM service_requests WHERE id = ? FOR UPDATE", id);
        return findById(id, ownerId);
    }

    /** Adds a STAFF entry to each unresolved request assigned to this person. */
    public void recordStaffChange(UUID staffId, String staffLabel, String change, UUID actorId, String actorUsername) {
        jdbc.update("""
                INSERT INTO request_history (request_id, field, old_value, new_value, actor_account_id, actor_username)
                SELECT id, 'STAFF', ?, ?, ?, ? FROM service_requests WHERE assignee_id = ? AND status <> 'RESOLVED'
                """, staffLabel, change, actorId, actorUsername, staffId);
    }

    public void recordChange(UUID id, String field, String oldValue, String newValue, UUID actorId, String actorUsername) {
        jdbc.update("""
                INSERT INTO request_history (request_id, field, old_value, new_value, actor_account_id, actor_username)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, field, oldValue, newValue, actorId, actorUsername);
    }

    public List<RequestHistoryEntry> findHistory(UUID id, Long beforeId, int limit) {
        return jdbc.query("""
                SELECT id, field, old_value, new_value, changed_at, actor_username
                FROM request_history WHERE request_id = ? AND (?::bigint IS NULL OR id < ?)
                ORDER BY id DESC LIMIT ?
                """, HISTORY_ROW_MAPPER, id, beforeId, beforeId, limit);
    }

    public List<RequestComment> findComments(UUID id, Long beforeId, int limit) {
        return jdbc.query("""
                SELECT id, body, created_at, author_username
                FROM request_comments WHERE request_id = ? AND (?::bigint IS NULL OR id < ?)
                ORDER BY id DESC LIMIT ?
                """, COMMENT_ROW_MAPPER, id, beforeId, beforeId, limit);
    }

    public RequestComment addComment(UUID id, String body, UUID authorId, String authorUsername) {
        return jdbc.queryForObject("""
                INSERT INTO request_comments (request_id, author_account_id, author_username, body)
                VALUES (?, ?, ?, ?)
                RETURNING id, body, created_at, author_username
                """, COMMENT_ROW_MAPPER, id, authorId, authorUsername, body);
    }
}
