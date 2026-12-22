package dev.elajeff.requesttracker;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;
import io.micrometer.core.instrument.MeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.transaction.support.TransactionTemplate;
import dev.elajeff.requesttracker.requests.RequestEscalation;

import static org.junit.jupiter.api.Assertions.*;

@AutoConfigureMetrics
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.servlet.session.cookie.secure=false")
class EscalationIntegrationTest extends RequestApiTest {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;
    @Autowired private RequestEscalation escalation;
    @Autowired private TransactionTemplate transactions;
    @Autowired private MeterRegistry meters;

    @Test
    void respondByFollowsPriorityAndOnlySupportCanRespond() throws Exception {
        var requester = account("REQUESTER");
        var support = account("SUPPORT");
        String path = "/api/requests/" + create(requester, "Waiting");
        assertEquals(201, requester.send("POST", path + "/comments", "{\"body\":\"Any news?\"}").statusCode());
        var waiting = json.readTree(requester.send("GET", path, null).body());
        assertEquals(Instant.parse(waiting.get("createdAt").asString()).plus(Duration.ofHours(24)),
                Instant.parse(waiting.get("respondBy").asString()));
        assertTrue(waiting.get("firstResponseAt").isNull());

        var raised = json.readTree(support.send("PATCH", path + "/priority", "{\"priority\":\"HIGH\"}").body());
        var change = json.readTree(support.send("GET", path + "/history?limit=1", null).body()).get("items").get(0);
        assertEquals(Instant.parse(change.get("changedAt").asString()).plus(Duration.ofHours(6)),
                Instant.parse(raised.get("respondBy").asString()));

        var reply = json.readTree(support.send("POST", path + "/comments", "{\"body\":\"On it\"}").body());
        var started = json.readTree(support.send("PATCH", path + "/status", "{\"status\":\"IN_PROGRESS\"}").body());
        assertEquals(reply.get("createdAt").asString(), started.get("firstResponseAt").asString());
        assertEquals(raised.get("respondBy").asString(), started.get("respondBy").asString());

        String silent = "/api/requests/" + create(requester, "Started without a comment");
        var moved = json.readTree(support.send("PATCH", silent + "/status", "{\"status\":\"IN_PROGRESS\"}").body());
        assertFalse(moved.get("firstResponseAt").isNull());
    }

    @Test
    void reopeningGivesTheRequestANewRespondByTime() throws Exception {
        var requester = account("REQUESTER");
        var support = account("SUPPORT");
        String id = create(requester, "Broken again");
        String path = "/api/requests/" + id;
        for (String status : List.of("IN_PROGRESS", "RESOLVED")) {
            assertEquals(409, support.send("POST", path + "/reopen", "{}").statusCode());
            assertEquals(200, support.send("PATCH", path + "/status", "{\"status\":\"" + status + "\"}").statusCode());
        }
        expire(id);
        assertEquals(404, account("REQUESTER").send("POST", path + "/reopen", "{}").statusCode());

        assertEquals(200, support.send("POST", path + "/reopen", "{\"reason\":\"Closed the wrong one\"}").statusCode());

        var reopened = read(requester, path);
        var change = read(requester, path + "/history?limit=1").get("items").get(0);
        assertEquals("NEW", reopened.get("status").asString());
        assertEquals("RESOLVED", change.get("oldValue").asString());
        assertTrue(reopened.get("firstResponseAt").isNull());
        assertEquals(Instant.parse(change.get("changedAt").asString()).plus(Duration.ofHours(24)),
                Instant.parse(reopened.get("respondBy").asString()));
        assertEquals("Closed the wrong one", read(requester, path + "/comments").get("items").get(0).get("body").asString());
    }

    @Test
    void overdueRequestsClimbOnePriorityPerWindowThenTurnUrgentOnce() throws Exception {
        var support = account("SUPPORT");
        String id = create(support, "Nobody answers");
        String path = "/api/requests/" + id;
        assertEquals(200, support.send("PATCH", path + "/priority", "{\"priority\":\"LOW\"}").statusCode());

        expire(id);
        escalation.escalateOverdue();
        escalation.escalateOverdue();
        assertEquals("MEDIUM", read(support, path).get("priority").asString());
        expire(id);
        escalation.escalateOverdue();
        assertFalse(read(support, path).get("urgent").asBoolean());

        expire(id);
        String overdueSince = read(support, path).get("respondBy").asString();
        escalation.escalateOverdue();
        escalation.escalateOverdue();
        var urgent = read(support, path);
        assertTrue(urgent.get("urgent").asBoolean());
        assertEquals("HIGH", urgent.get("priority").asString());
        assertEquals(overdueSince, urgent.get("respondBy").asString());
        assertEquals(List.of("URGENT No Yes system", "PRIORITY MEDIUM HIGH system", "PRIORITY LOW MEDIUM system"),
                jdbc.queryForList("SELECT concat_ws(' ', field, old_value, new_value, actor_username) FROM request_history "
                        + "WHERE request_id = ?::uuid AND actor_account_id IS NULL ORDER BY id DESC", String.class, id));
    }

    @Test
    void onlyNewRequestsWithoutASupportResponseEscalate() throws Exception {
        var requester = account("REQUESTER");
        var support = account("SUPPORT");
        String answered = create(requester, "Answered");
        assertEquals(201, support.send("POST", "/api/requests/" + answered + "/comments", "{\"body\":\"On it\"}").statusCode());
        String started = create(requester, "Started by a backend that records no response");
        jdbc.update("UPDATE service_requests SET status = 'IN_PROGRESS' WHERE id = ?::uuid", started);
        String waiting = create(requester, "Only the requester commented");
        assertEquals(201, requester.send("POST", "/api/requests/" + waiting + "/comments", "{\"body\":\"Any news?\"}").statusCode());
        String inTime = create(requester, "Still in time");
        List.of(answered, started, waiting).forEach(this::expire);

        escalation.escalateOverdue();

        for (var expected : Map.of(answered, "MEDIUM", started, "MEDIUM", waiting, "HIGH", inTime, "MEDIUM").entrySet()) {
            assertEquals(expected.getValue(), read(support, "/api/requests/" + expected.getKey()).get("priority").asString());
        }
    }

    @Test
    void responsesStatusAndPriorityChangesClearUrgent() throws Exception {
        var requester = account("REQUESTER");
        var support = account("SUPPORT");
        String supportName = support.session().get("user").get("username").asString();
        List<String> ids = new ArrayList<>();
        for (String title : List.of("Picked up", "Reprioritised", "Answered")) {
            String id = create(requester, title);
            jdbc.update("UPDATE service_requests SET priority = 'HIGH' WHERE id = ?::uuid", id);
            expire(id);
            ids.add(id);
        }
        escalation.escalateOverdue();
        assertEquals(200, support.send("PUT", "/api/requests/" + ids.get(2),
                "{\"title\":\"Answered later\",\"description\":\"Details\"}").statusCode());
        assertEquals(201, requester.send("POST", "/api/requests/" + ids.get(2) + "/comments", "{\"body\":\"Any news?\"}").statusCode());
        for (String id : ids) {
            assertTrue(read(support, "/api/requests/" + id).get("urgent").asBoolean());
        }
        assertUrgentGaugeMatchesTheDatabase();

        // The statements a backend from before this column runs.
        jdbc.update("UPDATE service_requests SET status = 'IN_PROGRESS' WHERE id = ?::uuid", ids.get(0));
        jdbc.update("UPDATE service_requests SET priority = 'MEDIUM' WHERE id = ?::uuid", ids.get(1));
        jdbc.update("INSERT INTO request_comments (request_id, author_account_id, author_username, body) "
                + "SELECT ?::uuid, id, username, 'On it' FROM login_accounts WHERE username = ?", ids.get(2), supportName);
        escalation.escalateOverdue();

        for (String id : ids) {
            assertFalse(read(support, "/api/requests/" + id).get("urgent").asBoolean());
        }
        assertUrgentGaugeMatchesTheDatabase();
    }

    @Test
    void escalationSkipsARequestLockedByAnotherTransaction() throws Exception {
        var support = account("SUPPORT");
        String id = create(support, "Being changed");
        // Falls due only after the lock is taken, so a scheduled run can't raise it first.
        jdbc.update("UPDATE service_requests SET respond_by = now() + interval '1 second' WHERE id = ?::uuid", id);

        transactions.executeWithoutResult(status -> {
            jdbc.queryForList("SELECT id FROM service_requests WHERE id = ?::uuid FOR UPDATE", id);
            jdbc.execute("SELECT pg_sleep(1.1)");
            assertDoesNotThrow(() -> CompletableFuture.runAsync(escalation::escalateOverdue).get(10, TimeUnit.SECONDS));
            assertEquals("MEDIUM", jdbc.queryForObject("SELECT priority FROM service_requests WHERE id = ?::uuid", String.class, id));
        });
    }

    @Test
    void oneRunRaisesAtMostAHundredRequests() {
        String title = "Backlog " + UUID.randomUUID();
        // Rolled back, so the scheduled job never sees these rows.
        transactions.executeWithoutResult(status -> {
            jdbc.update("INSERT INTO service_requests (id, title, description, priority) "
                    + "SELECT gen_random_uuid(), ?, 'Details', 'LOW' FROM generate_series(1, 101)", title);
            jdbc.update("UPDATE service_requests SET respond_by = '2000-01-01Z' WHERE title = ?", title);

            escalation.escalateOverdue();

            assertEquals(100, jdbc.queryForObject(
                    "SELECT count(*) FROM service_requests WHERE title = ? AND priority = 'MEDIUM'", Integer.class, title));
            status.setRollbackOnly();
        });
    }

    @Test
    void escalationRunsAtStartupAndThenEveryMinute(@Autowired ScheduledTaskHolder scheduled) {
        var job = scheduled.getScheduledTasks().stream().map(ScheduledTask::getTask)
                .filter(task -> task.toString().endsWith("RequestEscalation.escalateOverdue")).findFirst().orElseThrow();
        var repeating = assertInstanceOf(FixedDelayTask.class, job);
        assertEquals(Duration.ZERO, repeating.getInitialDelayDuration());
        assertEquals(Duration.ofMinutes(1), repeating.getIntervalDuration());
    }

    @Test
    void migrationGivesExistingRequestsANewWindowAndTheirFirstSupportResponse() {
        String schema = "response_migration_" + UUID.randomUUID().toString().replace("-", "");
        try {
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("9").load().migrate();
            UUID requester = UUID.randomUUID();
            UUID support = UUID.randomUUID();
            String account = "INSERT INTO " + schema + ".login_accounts(id,username,password_hash,role) VALUES (?, ?, 'unused', ?)";
            jdbc.update(account, requester, "requester", "REQUESTER");
            jdbc.update(account, support, "support", "SUPPORT");
            UUID started = UUID.randomUUID();
            UUID answered = UUID.randomUUID();
            String request = "INSERT INTO " + schema + ".service_requests(id,title,description,priority,created_at) "
                    + "VALUES (?, 'Existing', 'Details', ?, '2026-01-01Z')";
            jdbc.update(request, started, "HIGH");
            jdbc.update(request, answered, "LOW");
            jdbc.update("INSERT INTO " + schema + ".request_history(request_id,field,old_value,new_value,changed_at) "
                    + "VALUES (?, 'STATUS', 'NEW', 'IN_PROGRESS', '2026-01-03Z')", started);
            String comment = "INSERT INTO " + schema + ".request_comments(request_id,author_account_id,author_username,body,created_at) "
                    + "VALUES (?, ?, 'unused', 'Details', ?::timestamptz)";
            jdbc.update(comment, started, support, "2026-01-04Z");
            jdbc.update(comment, answered, requester, "2026-01-02Z");
            jdbc.update(comment, answered, support, "2026-01-05Z");

            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).load().migrate();

            String migrated = "SELECT first_response_at = ?::timestamptz AND respond_by > now() + ?::interval - interval '1 minute' "
                    + "AND respond_by <= now() + ?::interval FROM " + schema + ".service_requests WHERE id = ?";
            assertTrue(jdbc.queryForObject(migrated, Boolean.class, "2026-01-03Z", "6 hours", "6 hours", started));
            assertTrue(jdbc.queryForObject(migrated, Boolean.class, "2026-01-05Z", "72 hours", "72 hours", answered));
        } finally {
            jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    private void expire(String id) {
        jdbc.update("UPDATE service_requests SET respond_by = now() - interval '1 minute' WHERE id = ?::uuid", id);
    }

    private void assertUrgentGaugeMatchesTheDatabase() {
        assertEquals(jdbc.queryForObject("SELECT count(*) FROM service_requests WHERE urgent", Double.class),
                meters.get("service.requests.urgent").gauge().value());
    }
}
