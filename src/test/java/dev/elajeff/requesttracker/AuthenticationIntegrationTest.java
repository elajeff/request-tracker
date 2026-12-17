package dev.elajeff.requesttracker;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import dev.elajeff.requesttracker.email.EmailSender;
import dev.elajeff.requesttracker.requests.RequestEscalation;
import dev.elajeff.requesttracker.security.AccountAdministration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

@AutoConfigureMetrics
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.servlet.session.cookie.secure=false")
class AuthenticationIntegrationTest {
    @Value("${local.server.port}") private int port;
    @Autowired private AccountAdministration accounts;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JsonMapper json;
    @Autowired private DataSource dataSource;
    @Autowired private RequestEscalation escalation;
    @Autowired private TransactionTemplate transactions;
    @Autowired private MeterRegistry meters;

    @Test
    void loginRotatesSessionAndLogoutRequiresCsrfAndInvalidatesIt() throws Exception {
        var client = new ApiSession(port, json);
        assertTrue(client.session().get("user").isNull());
        assertTrue(client.session().path("demoPassword").isNull());
        String initialCookie = cookie(client);
        String username = username();
        String password = UUID.randomUUID().toString();
        accounts.create(username, "REQUESTER", password);
        var login = client.login(username, password);
        assertEquals(204, login.statusCode());
        assertTrue(!initialCookie.equals(cookie(client)), "Login must rotate the session identifier");
        assertEquals(username, client.session().get("user").get("username").asString());
        String sessionCookie = login.headers().allValues("set-cookie").toString();
        assertTrue(sessionCookie.contains("HttpOnly"));
        assertTrue(sessionCookie.contains("SameSite=Lax"));
        assertEquals(403, raw(client, "POST", "/api/session/logout", null, null).statusCode());
        assertEquals(204, client.send("POST", "/api/session/logout", null).statusCode());
        assertEquals(401, client.send("GET", "/api/requests", null).statusCode());
        assertTrue(client.session().get("user").isNull());
    }

    @Test
    void disablingAnAccountEndsItsSessionsAndLoginErrorsLookAlike() throws Exception {
        String username = username();
        String password = UUID.randomUUID().toString();
        accounts.create(username, "REQUESTER", password);
        var first = new ApiSession(port, json);
        var second = new ApiSession(port, json);
        assertEquals(204, first.login(username, password).statusCode());
        assertEquals(204, second.login(username, password).statusCode());
        accounts.setEnabled(username, false);
        for (var client : List.of(first, second)) {
            assertEquals(401, client.send("GET", "/api/requests", null).statusCode());
        }
        var errors = new ApiSession(port, json);
        var disabled = errors.login(username, password);
        var missing = errors.login(username(), password);
        var wrong = errors.login(username, UUID.randomUUID().toString());
        assertEquals(401, disabled.statusCode());
        assertEquals(disabled.statusCode(), missing.statusCode());
        assertEquals(disabled.body(), missing.body());
        assertEquals(disabled.body(), wrong.body());
        // Direct database deactivation must also invalidate an already authenticated session.
        var live = account("REQUESTER");
        String name = live.session().get("user").get("username").asString();
        assertEquals(disabled.body(), errors.login(name, UUID.randomUUID().toString()).body());
        jdbc.update("UPDATE login_accounts SET enabled=false WHERE username=?", name);
        assertEquals(401, live.send("GET", "/api/session", null).statusCode());
    }

    @Test
    void apiNeedsSignInAndChangesNeedACsrfToken() throws Exception {
        var anonymous = new ApiSession(port, json);
        var unauthenticated = anonymous.send("GET", "/api/requests", null);
        assertEquals(401, unauthenticated.statusCode());
        assertEquals("Sign in required", json.readTree(unauthenticated.body()).get("detail").asString());
        assertEquals(401, anonymous.send("GET", "/api/staff", null).statusCode());
        assertEquals(403, raw(anonymous, "POST", "/api/session/login", "username=missing&password=missing", null).statusCode());
        var support = account("SUPPORT");
        for (String csrf : new String[] {null, "invalid"}) {
            assertEquals(403, raw(support, "POST", "/api/requests", "{\"title\":\"Blocked\",\"description\":\"Blocked\"}", csrf).statusCode());
        }
        String id = create(support, "CSRF target");
        for (var call : List.of(List.of("PUT", "/api/requests/" + id),
                List.of("PATCH", "/api/requests/" + id + "/priority"), List.of("POST", "/api/staff"))) {
            assertEquals(403, raw(support, call.get(0), call.get(1), "{}", null).statusCode());
        }
        assertEquals(200, support.send("GET", "/api/requests/" + id, null).statusCode());
    }

    @Test
    void pageFilesAreOpenAndResponsesCarryTheBrowserPolicies() throws Exception {
        var anonymous = new ApiSession(port, json);
        var session = anonymous.send("GET", "/api/session", null);
        assertEquals("same-origin", session.headers().firstValue("Referrer-Policy").orElseThrow());
        assertTrue(session.headers().firstValue("Content-Security-Policy").orElseThrow().contains("frame-ancestors 'none'"));
        // The frontend build is only on the classpath in the Dockerfile.vercel image, so open page paths are 404 here.
        for (String path : List.of("/", "/assets/missing.js")) {
            assertEquals(404, anonymous.send("GET", path, null).statusCode());
        }
        assertEquals(401, anonymous.send("GET", "/missing", null).statusCode());
    }

    @Test
    void requestersCannotForgeFieldsOrUseSupportActions() throws Exception {
        var requester = account("REQUESTER");
        var other = account("REQUESTER");
        String id = create(requester, "Owned");
        String owner = requester.session().get("user").get("id").asString();
        assertEquals(owner, jdbc.queryForObject("SELECT owner_id::text FROM service_requests WHERE id=?::uuid", String.class, id));
        for (var forged : List.of(Map.of("ownerId", UUID.randomUUID().toString()), Map.of("role", "SUPPORT"), Map.of("status", "RESOLVED"))) {
            var body = new java.util.HashMap<String, String>(forged);
            body.put("title", "Forged");
            body.put("description", "Details");
            assertEquals(400, requester.send("POST", "/api/requests", json.writeValueAsString(body)).statusCode());
        }
        assertEquals(403, requester.send("POST", "/api/requests", "{\"title\":\"Forged\",\"description\":\"Details\",\"priority\":\"HIGH\"}").statusCode());
        assertEquals(400, requester.send("PUT", "/api/requests/" + id,
                "{\"title\":\"Keep owner\",\"description\":\"Details\",\"ownerId\":null}").statusCode());
        for (String path : List.of("/api/staff", "/api/staff/" + UUID.randomUUID())) {
            for (String method : List.of("GET", "POST", "PUT", "PATCH", "DELETE")) {
                assertEquals(403, requester.send(method, path, method.equals("GET") ? null : "{}").statusCode());
            }
        }
        for (String operation : List.of("status", "priority", "assignment")) {
            assertEquals(403, requester.send("PATCH", "/api/requests/" + id + "/" + operation, "{}").statusCode());
        }
        for (String path : List.of("/api/requests/" + id, "/api/requests/" + id + "/history?limit=1&cursor=999999")) {
            assertEquals(404, other.send("GET", path, null).statusCode());
        }
        assertEquals(404, other.send("PUT", "/api/requests/" + id, "{\"title\":\"Attack\",\"description\":\"Attack\"}").statusCode());
    }

    @Test
    void requestersCanOnlyEditNewRequestsAndHistoryNamesTheActor() throws Exception {
        var requester = account("REQUESTER");
        var support = account("SUPPORT");
        String id = create(requester, "Original");
        assertEquals(200, requester.send("PUT", "/api/requests/" + id, "{\"title\":\"Edited\",\"description\":\"Changed\"}").statusCode());
        assertEquals(200, support.send("PATCH", "/api/requests/" + id + "/status", "{\"status\":\"IN_PROGRESS\"}").statusCode());
        assertEquals(409, requester.send("PUT", "/api/requests/" + id, "{\"title\":\"Late\",\"description\":\"Late\"}").statusCode());
        var history = json.readTree(requester.send("GET", "/api/requests/" + id + "/history", null).body()).get("items");
        assertEquals(4, history.size());
        assertEquals(support.session().get("user").get("username").asString(), history.get(0).get("actorUsername").asString());
        assertEquals("NEW", history.get(0).get("oldValue").asString());
        assertEquals("IN_PROGRESS", history.get(0).get("newValue").asString());
        assertEquals(requester.session().get("user").get("username").asString(), history.get(3).get("actorUsername").asString());
        assertEquals(200, support.send("PUT", "/api/requests/" + id, "{\"title\":\"Support edit\",\"description\":\"Changed\"}").statusCode());
    }

    @Test
    void savingDetailsFromAnOlderDraftDoesNotOverwriteAnotherEdit() throws Exception {
        var requester = account("REQUESTER");
        var support = account("SUPPORT");
        String path = "/api/requests/" + create(requester, "Original title");
        var original = Map.of("title", "Original title", "description", "Details");

        assertEquals(200, support.send("PATCH", path + "/priority", "{\"priority\":\"HIGH\"}").statusCode());
        String supportEdit = json.writeValueAsString(
                Map.of("title", "Support title", "description", "Details", "original", original));
        var first = support.send("PUT", path, supportEdit);
        assertEquals(200, first.statusCode(), first.body());
        var resent = support.send("PUT", path, supportEdit);
        assertEquals(200, resent.statusCode(), resent.body());

        var stale = requester.send("PUT", path, json.writeValueAsString(
                Map.of("title", "Original title", "description", "Requester edit", "original", original)));
        assertEquals(409, stale.statusCode(), stale.body());
        var current = json.readTree(requester.send("GET", path, null).body());
        assertEquals("Support title", current.get("title").asString());
        assertEquals("Details", current.get("description").asString());
        assertEquals("HIGH", current.get("priority").asString());
    }

    @Test
    void requestersOnlySeeTheirOwnRequestsAndHistory() throws Exception {
        var requester = account("REQUESTER");
        var other = account("REQUESTER");
        var support = account("SUPPORT");
        String query = UUID.randomUUID().toString();
        String staff = json.readTree(support.send("POST", "/api/staff", "{\"name\":\"Filter target\"}").body()).get("id").asString();
        List<String> owned = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String id = create(requester, query);
            owned.add(id);
            assertEquals(200, support.send("PATCH", "/api/requests/" + id + "/assignment", "{\"staffId\":\"" + staff + "\"}").statusCode());
            create(other, query);
        }
        String unassigned = create(requester, query);
        String legacy = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO service_requests(id,title,description) VALUES (?::uuid,?, 'Legacy')", legacy, query);
        jdbc.update("UPDATE service_requests SET created_at='2026-01-01' WHERE title=?", query);
        owned.sort(java.util.Comparator.reverseOrder());
        var found = new ArrayList<String>();
        String cursor = null;
        do {
            String path = "/api/requests?q=" + query + "&staffId=" + staff + "&limit=2&ownerId=" + UUID.randomUUID()
                    + (cursor == null ? "" : "&cursor=" + cursor);
            var page = json.readTree(requester.send("GET", path, null).body());
            assertEquals(6, page.get("counts").get("total").asInt());
            page.get("items").forEach(item -> found.add(item.get("id").asString()));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
        } while (cursor != null);
        assertEquals(owned, found);
        var unassignedPage = json.readTree(requester.send("GET", "/api/requests?q=" + query + "&unassigned=true", null).body());
        assertEquals(1, unassignedPage.get("items").size());
        assertEquals(unassigned, unassignedPage.get("items").get(0).get("id").asString());
        assertEquals(404, requester.send("GET", "/api/requests/" + legacy, null).statusCode());
        assertEquals(200, support.send("GET", "/api/requests/" + legacy, null).statusCode());
        var first = json.readTree(requester.send("GET", "/api/requests/" + owned.getFirst() + "/history?limit=1", null).body());
        assertFalse(first.get("nextCursor").isNull());
        String historyPath = "/api/requests/" + owned.getFirst() + "/history?limit=1&cursor=" + first.get("nextCursor").asString();
        var last = json.readTree(requester.send("GET", historyPath, null).body());
        assertEquals("CREATED", last.get("items").get(0).get("field").asString());
        assertTrue(last.get("nextCursor").isNull());
        assertEquals(404, other.send("GET", historyPath, null).statusCode());
    }

    @Test
    void commentsAreListedNewestFirstAndHiddenFromOtherRequesters() throws Exception {
        var requester = account("REQUESTER");
        var other = account("REQUESTER");
        var support = account("SUPPORT");
        String id = create(requester, "Commented");
        String path = "/api/requests/" + id + "/comments";
        var posted = requester.send("POST", path, "{\"body\":\"  First comment  \"}");
        assertEquals(201, posted.statusCode(), posted.body());
        assertEquals(201, support.send("POST", path, "{\"body\":\"Second comment\"}").statusCode());
        var items = json.readTree(requester.send("GET", path, null).body()).get("items");
        assertEquals("Second comment", items.get(0).get("body").asString());
        assertEquals(support.session().get("user").get("username").asString(), items.get(0).get("authorUsername").asString());
        assertEquals("First comment", items.get(1).get("body").asString());
        assertEquals(requester.session().get("user").get("username").asString(), items.get(1).get("authorUsername").asString());
        var first = json.readTree(requester.send("GET", path + "?limit=1", null).body());
        var older = json.readTree(requester.send("GET", path + "?limit=1&cursor=" + first.get("nextCursor").asString(), null).body());
        assertEquals("First comment", older.get("items").get(0).get("body").asString());
        assertTrue(older.get("nextCursor").isNull());
        assertEquals(400, requester.send("POST", path, "{\"body\":\"   \"}").statusCode());
        assertEquals(404, other.send("GET", path, null).statusCode());
        assertEquals(404, other.send("POST", path, "{\"body\":\"Not mine\"}").statusCode());
    }

    @Test
    void legacyRequestCanBeClaimedOnceAndIsRecordedInHistory() throws Exception {
        var requester = account("REQUESTER");
        String username = requester.session().get("user").get("username").asString();
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO service_requests(id,title,description) VALUES (?, 'Legacy', 'Keep')", id);
        accounts.claimLegacy(username, id);
        assertEquals(200, requester.send("GET", "/api/requests/" + id, null).statusCode());
        assertThrows(ResponseStatusException.class, () -> accounts.claimLegacy(username, id));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM request_history WHERE request_id=?", Integer.class, id));
        assertNull(jdbc.queryForObject("SELECT actor_username FROM request_history WHERE request_id=?", String.class, id));
        assertTrue(jdbc.queryForObject("SELECT new_value FROM request_history WHERE request_id=?", String.class, id).startsWith(username + " ["));
    }

    @Test
    void migrationPreservesLegacyDataWithoutInventingOwnersOrActors() {
        String schema = "auth_migration_" + UUID.randomUUID().toString().replace("-", "");
        try {
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("5").load().migrate();
            UUID id = UUID.randomUUID();
            UUID staff = UUID.randomUUID();
            jdbc.update("INSERT INTO " + schema + ".support_staff(id,name,active) VALUES (?, 'Preserved staff', false)", staff);
            jdbc.update("INSERT INTO " + schema + ".service_requests(id,title,description,assignee_id) VALUES (?, 'Legacy', 'Unchanged', ?)", id, staff);
            jdbc.update("INSERT INTO " + schema + ".request_history(request_id,field,old_value,new_value) VALUES (?, 'ASSIGNEE', 'Old name', 'Preserved name')", id);
            var before = jdbc.queryForList("SELECT * FROM " + schema + ".service_requests");
            var history = jdbc.queryForList("SELECT id,request_id,field,old_value,new_value,changed_at FROM " + schema + ".request_history");
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).load().migrate();
            var after = jdbc.queryForList("SELECT * FROM " + schema + ".service_requests");
            assertNull(after.getFirst().remove("owner_id"));
            assertNotNull(after.getFirst().remove("respond_by"));
            assertNull(after.getFirst().remove("first_response_at"));
            assertEquals(false, after.getFirst().remove("urgent"));
            assertEquals(before, after);
            assertEquals(history, jdbc.queryForList("SELECT id,request_id,field,old_value,new_value,changed_at FROM " + schema + ".request_history"));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + schema + ".request_history WHERE actor_account_id IS NOT NULL OR actor_username IS NOT NULL", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + schema + ".login_accounts", Integer.class));
            assertEquals("6", jdbc.queryForObject("SELECT version FROM " + schema + ".flyway_schema_history WHERE version='6' AND success", String.class));
        } finally {
            jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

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
    void nothingIsQueuedWithoutAMailServer() throws Exception {
        var requester = account("REQUESTER");
        var support = account("SUPPORT");
        String id = create(requester, "No mail server");
        jdbc.update("UPDATE login_accounts SET email = 'owner@example.com' "
                + "WHERE id = (SELECT owner_id FROM service_requests WHERE id = ?::uuid)", id);
        assertEquals(201, support.send("POST", "/api/requests/" + id + "/comments", "{\"body\":\"On it\"}").statusCode());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM email_outbox WHERE request_id = ?::uuid", Integer.class, id));
    }

    @Test
    void accountCommandsStartWithoutTheBackgroundJobs() {
        try (var command = new SpringApplicationBuilder(RequestTrackerApplication.class).web(WebApplicationType.NONE)
                .run("--spring.mail.host=127.0.0.1")) {
            assertEquals(0, command.getBeanNamesForType(RequestEscalation.class).length);
            assertEquals(0, command.getBeanNamesForType(EmailSender.class).length);
        }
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

    @Test
    void anonymousUsersOnlyGetBasicHealthAndMetrics() throws Exception {
        var anonymous = new ApiSession(port, json);
        for (String path : List.of("/actuator/health", "/actuator/health/readiness", "/actuator/health/liveness")) {
            var response = anonymous.send("GET", path, null);
            assertEquals(200, response.statusCode());
            assertEquals("UP", json.readTree(response.body()).get("status").asString());
            assertFalse(response.body().contains("components"));
            assertFalse(response.body().contains("details"));
            assertEquals(403, anonymous.send("POST", path, "{}").statusCode());
        }
        assertEquals(200, anonymous.send("GET", "/actuator/prometheus", null).statusCode());
        for (String path : List.of("/actuator/env", "/actuator/health/db", "/actuator", "/error", "/login", "/api/session/login")) {
            assertEquals(401, anonymous.send("GET", path, null).statusCode());
        }
    }

    private ApiSession account(String role) throws Exception {
        String name = username();
        String password = UUID.randomUUID().toString();
        accounts.create(name, role, password);
        var client = new ApiSession(port, json);
        assertEquals(204, client.login(name, password).statusCode());
        return client;
    }

    private String create(ApiSession client, String title) throws Exception {
        var response = client.send("POST", "/api/requests", json.writeValueAsString(Map.of("title", title, "description", "Details")));
        assertEquals(201, response.statusCode(), response.body());
        return json.readTree(response.body()).get("id").asString();
    }

    private JsonNode read(ApiSession client, String path) throws Exception {
        var response = client.send("GET", path, null);
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body());
    }

    private void expire(String id) {
        jdbc.update("UPDATE service_requests SET respond_by = now() - interval '1 minute' WHERE id = ?::uuid", id);
    }

    private void assertUrgentGaugeMatchesTheDatabase() {
        assertEquals(jdbc.queryForObject("SELECT count(*) FROM service_requests WHERE urgent", Double.class),
                meters.get("service.requests.urgent").gauge().value());
    }

    private String username() { return "user-" + UUID.randomUUID(); }

    private String cookie(ApiSession client) {
        return ((java.net.CookieManager) client.client.cookieHandler().orElseThrow()).getCookieStore().getCookies().toString();
    }

    private HttpResponse<String> raw(ApiSession client, String method, String path, String body, String csrf) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", path.endsWith("/login") ? "application/x-www-form-urlencoded" : "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (csrf != null) request.header("X-CSRF-TOKEN", csrf);
        return client.client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
