package dev.elajeff.requesttracker.email;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class EmailOutbox {
    private final JdbcTemplate jdbc;
    private final boolean mailConfigured;

    public EmailOutbox(JdbcTemplate jdbc, @Value("${spring.mail.host:}") String mailHost) {
        this.jdbc = jdbc;
        this.mailConfigured = !mailHost.isEmpty();
    }

    /**
     * Queues an email to the owner of a request, unless the owner made the change. Call it in the transaction
     * that makes the change. Without a mail server nothing is queued, so nothing waits to be sent later.
     */
    public void queueForOwner(UUID requestId, UUID actorId, String title, String body) {
        if (!mailConfigured) return;
        // The subject is a mail header, where a line break would start another header.
        String subject = "Update on your request: " + title.replaceAll("[\\p{Cntrl}\\s]+", " ");
        jdbc.update("""
                INSERT INTO email_outbox (request_id, recipient, subject, body)
                SELECT r.id, a.email, ?, ? FROM service_requests r JOIN login_accounts a ON a.id = r.owner_id
                WHERE r.id = ? AND a.enabled AND a.email IS NOT NULL AND a.id <> ?
                """, subject, body, requestId, actorId);
    }

    /** The email that has been due longest, locked until commit. Skips any another backend is sending. */
    Optional<QueuedEmail> lockNextDue() {
        return jdbc.query("""
                SELECT id, recipient, subject, body, attempts FROM email_outbox
                WHERE failed_at IS NULL AND next_attempt_at <= now()
                ORDER BY next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, number) -> new QueuedEmail(row.getLong("id"), row.getString("recipient"),
                        row.getString("subject"), row.getString("body"), row.getInt("attempts"))).stream().findFirst();
    }

    void delete(long id) {
        jdbc.update("DELETE FROM email_outbox WHERE id = ?", id);
    }

    void retryAfter(long id, Duration delay) {
        jdbc.update("UPDATE email_outbox SET attempts = attempts + 1, "
                + "next_attempt_at = now() + ? * interval '1 second' WHERE id = ?", delay.toSeconds(), id);
    }

    void giveUp(long id) {
        jdbc.update("UPDATE email_outbox SET attempts = attempts + 1, failed_at = now() WHERE id = ?", id);
    }

    int countQueued() {
        return jdbc.queryForObject("SELECT count(*) FROM email_outbox WHERE failed_at IS NULL", Integer.class);
    }

    int countFailed() {
        return jdbc.queryForObject("SELECT count(*) FROM email_outbox WHERE failed_at IS NOT NULL", Integer.class);
    }
}
