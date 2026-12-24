package dev.elajeff.requesttracker.requests;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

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

    private static final RowMapper<RequestComment> COMMENT_ROW_MAPPER = (row, number) -> new RequestComment(
            row.getLong("id"), row.getString("body"), row.getTimestamp("created_at").toInstant(),
            row.getString("author_username"));

    // Cards show the first 8 characters of the ID.
    private static final Pattern SHOWN_OR_WHOLE_ID =
            Pattern.compile("[0-9a-fA-F]{8}((-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})?");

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

    /**
     * Also sets the first response time if there is none. In one UPDATE, because a second one in the same transaction
     * makes Postgres check the assignee again, which deadlocks with a rename of that person.
     */
    public void updateStatus(UUID id, ServiceRequestStatus status) {
        jdbc.update("UPDATE service_requests SET status = ?, first_response_at = coalesce(first_response_at, now()) WHERE id = ?",
                status.name(), id);
    }

    /** Back to NEW and waiting for a first response. Writing priority starts a new respond-by window, see V10. */
    public void reopen(UUID id) {
        jdbc.update("UPDATE service_requests SET status = 'NEW', first_response_at = NULL, priority = priority WHERE id = ?", id);
    }

    public void updatePriority(UUID id, ServiceRequestPriority priority) {
        jdbc.update("UPDATE service_requests SET priority = ? WHERE id = ?", priority.name(), id);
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
        // The left side of LIKE is the expression in service_requests_text_idx.
        String sql = SELECT_REQUEST + """
                WHERE (lower(r.title || ' ' || r.description) LIKE lower(?)
                    OR r.assignee_id = ANY (?)""";
        List<Object> parameters = new ArrayList<>();
        parameters.add("%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        parameters.add(namedStaff.toArray(UUID[]::new));
        if (SHOWN_OR_WHOLE_ID.matcher(query).matches()) {
            sql += " OR r.id BETWEEN ? AND ?";
            parameters.add(UUID.fromString(query + "00000000-0000-0000-0000-000000000000".substring(query.length())));
            parameters.add(UUID.fromString(query + "ffffffff-ffff-ffff-ffff-ffffffffffff".substring(query.length())));
        }
        sql += ")";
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
