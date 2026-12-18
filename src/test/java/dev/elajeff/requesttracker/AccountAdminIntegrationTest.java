package dev.elajeff.requesttracker;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import dev.elajeff.requesttracker.security.AccountAdministration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.servlet.session.cookie.secure=false", "demo.password=demo-password-for-tests",
                "demo.owner=demo-owner"})
class AccountAdminIntegrationTest extends SupportApiTest {
    @Value("${local.server.port}") private int port;
    @Value("${demo.password}") private String demoPassword;
    @Autowired private JsonMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AccountAdministration accounts;
    @Autowired private TransactionTemplate transactions;
    @Autowired private PasswordEncoder passwords;

    @Test
    void supportCreatesListsAndDisablesAccounts() throws Exception {
        String name = username();
        String password = password();
        var created = send("POST", "/api/accounts", Map.of("username", name, "role", "REQUESTER", "password", password));
        assertEquals(201, created.statusCode(), created.body());
        assertTrue(created.headers().firstValue("Location").isEmpty());
        assertFalse(created.body().contains("password"));
        JsonNode account = json.readTree(created.body());
        assertEquals("REQUESTER", account.get("role").asString());
        assertTrue(account.get("enabled").asBoolean());

        JsonNode page = read(send("GET", "/api/accounts?q=" + name.toUpperCase(), null));
        assertEquals(1, page.get("items").size());
        assertEquals(name, page.get("items").get(0).get("username").asString());
        assertFalse(page.toString().contains("password"));

        var user = login(name, password);
        assertFalse(read(send("PATCH", "/api/accounts/" + name + "/enabled", Map.of("enabled", false))).get("enabled").asBoolean());
        assertEquals(401, user.send("GET", "/api/requests", null).statusCode());
        assertEquals(401, new ApiSession(port, json).login(name, password).statusCode());
        assertTrue(read(send("PATCH", "/api/accounts/" + name + "/enabled", Map.of("enabled", true))).get("enabled").asBoolean());
        login(name, password);
    }

    @Test
    void roleChangesAndPasswordResetsEndExistingSessions() throws Exception {
        String name = username();
        String password = password();
        accounts.create(name, "REQUESTER", password);
        var user = login(name, password);
        assertEquals(403, user.send("GET", "/api/staff", null).statusCode());

        assertEquals("SUPPORT", read(send("PATCH", "/api/accounts/" + name + "/role", Map.of("role", "SUPPORT"))).get("role").asString());
        assertEquals(401, user.send("GET", "/api/requests", null).statusCode());
        assertEquals(200, login(name, password).send("GET", "/api/staff", null).statusCode());

        var current = login(name, password);
        String newPassword = password();
        assertEquals(204, send("PUT", "/api/accounts/" + name + "/password", Map.of("password", newPassword)).statusCode());
        assertEquals(401, current.send("GET", "/api/requests", null).statusCode());
        assertEquals(401, new ApiSession(port, json).login(name, password).statusCode());
        login(name, newPassword);
        String hash = jdbc.queryForObject("SELECT password_hash FROM login_accounts WHERE username=?", String.class, name);
        assertTrue(hash.startsWith("{bcrypt}"));
    }

    @Test
    void sessionEndsWhenTheRoleChangedWithoutEndingSessions() throws Exception {
        String name = username();
        String password = password();
        accounts.create(name, "SUPPORT", password);
        var user = login(name, password);
        assertEquals(200, user.send("GET", "/api/staff", null).statusCode());

        jdbc.update("UPDATE login_accounts SET role = 'REQUESTER' WHERE username = ?", name);
        assertEquals(401, user.send("GET", "/api/requests", null).statusCode());
    }

    @Test
    void settingTheSameRoleKeepsExistingSessions() throws Exception {
        String name = username();
        String password = password();
        accounts.create(name, "REQUESTER", password);
        var user = login(name, password);

        assertEquals("REQUESTER", read(send("PATCH", "/api/accounts/" + name + "/role", Map.of("role", "REQUESTER"))).get("role").asString());
        assertEquals(200, user.send("GET", "/api/requests", null).statusCode());
    }

    @Test
    void invalidInputUnknownAccountsAndDuplicatesAreRejected() throws Exception {
        String name = username();
        accounts.create(name, "REQUESTER", password());
        assertEquals(409, send("POST", "/api/accounts", Map.of("username", name, "role", "REQUESTER", "password", password())).statusCode());
        for (Object body : List.of(
                Map.of("username", "Bad Name", "role", "REQUESTER", "password", password()),
                Map.of("username", "system", "role", "REQUESTER", "password", password()),
                Map.of("username", username(), "role", "ADMIN", "password", password()),
                Map.of("username", username(), "role", "REQUESTER", "password", "short"),
                Map.of("username", username(), "role", "REQUESTER", "password", "é".repeat(37)),
                Map.of())) {
            assertEquals(400, send("POST", "/api/accounts", body).statusCode());
        }
        assertEquals(400, send("PATCH", "/api/accounts/" + name + "/role", Map.of("role", "ADMIN")).statusCode());
        assertEquals(400, send("PATCH", "/api/accounts/" + name + "/enabled", Map.of()).statusCode());
        assertEquals(400, send("PUT", "/api/accounts/" + name + "/password", Map.of("password", "short")).statusCode());
        String missing = username();
        assertEquals(404, send("PATCH", "/api/accounts/" + missing + "/enabled", Map.of("enabled", false)).statusCode());
        assertEquals(404, send("PATCH", "/api/accounts/" + missing + "/role", Map.of("role", "SUPPORT")).statusCode());
        assertEquals(404, send("PUT", "/api/accounts/" + missing + "/password", Map.of("password", password())).statusCode());
        assertEquals(400, send("GET", "/api/accounts?limit=0", null).statusCode());
        assertEquals(400, send("GET", "/api/accounts?cursor=Bad", null).statusCode());
        JsonNode first = read(send("GET", "/api/accounts?limit=1", null));
        JsonNode second = read(send("GET", "/api/accounts?limit=1&cursor=" + first.get("nextCursor").asString(), null));
        assertTrue(first.get("items").get(0).get("username").asString()
                .compareTo(second.get("items").get(0).get("username").asString()) < 0);
    }

    @Test
    void requestersCannotUseTheAccountApi() throws Exception {
        String name = username();
        String password = password();
        accounts.create(name, "REQUESTER", password);
        var requester = login(name, password);
        assertEquals(403, requester.send("GET", "/api/accounts", null).statusCode());
        assertEquals(403, requester.send("PATCH", "/api/accounts/" + name + "/role",
                json.writeValueAsString(Map.of("role", "SUPPORT"))).statusCode());
        assertEquals(401, new ApiSession(port, json).send("GET", "/api/accounts", null).statusCode());
    }

    @Test
    void theLastActiveSupportAccountCannotBeDisabledOrDemoted() {
        String last = username();
        accounts.create(last, "SUPPORT", password());
        // Other tests leave SUPPORT accounts behind, so switch them off here and roll everything back afterwards.
        transactions.executeWithoutResult(status -> {
            jdbc.update("UPDATE login_accounts SET enabled = false WHERE role = 'SUPPORT' AND username <> ?", last);
            var disable = assertThrows(ResponseStatusException.class, () -> accounts.setEnabled(last, false));
            assertEquals(409, disable.getStatusCode().value());
            var demote = assertThrows(ResponseStatusException.class, () -> accounts.changeRole(last, "REQUESTER"));
            assertEquals(409, demote.getStatusCode().value());
            accounts.setEnabled(last, true);
            accounts.changeRole(last, "SUPPORT");
            status.setRollbackOnly();
        });
        // With another SUPPORT account active, the same changes are allowed.
        accounts.setEnabled(last, false);
        accounts.setEnabled(last, true);
        accounts.changeRole(last, "REQUESTER");
    }

    @Test
    void supportSetsAndRemovesAnEmailAddress() throws Exception {
        String name = username();
        var created = send("POST", "/api/accounts", Map.of("username", name, "role", "REQUESTER",
                "password", password(), "email", " a@example.com "));
        assertEquals("a@example.com", json.readTree(created.body()).get("email").asString());
        String path = "/api/accounts/" + name + "/email";
        assertEquals("b@example.com", read(send("PUT", path, Map.of("email", "b@example.com"))).get("email").asString());
        for (String invalid : List.of("nobody", "a@example.com,b@example.com", "a@example.com\r\nBcc: b@example.com")) {
            assertEquals(400, send("PUT", path, Map.of("email", invalid)).statusCode(), invalid);
        }
        assertTrue(read(send("PUT", path, Map.of("email", ""))).get("email").isNull());
        assertEquals(403, send("PUT", "/api/accounts/demo-requester/email", Map.of("email", "a@example.com")).statusCode());
    }

    @Test
    void demoAccountsSignInWithThePasswordTheSessionShows() throws Exception {
        // As if DEMO_PASSWORD had changed, and demo-requester was changed while demo mode was off.
        jdbc.update("UPDATE login_accounts SET password_hash = ? WHERE username = 'demo-support'", passwords.encode(password()));
        jdbc.update("UPDATE login_accounts SET enabled = false, role = 'SUPPORT' WHERE username = 'demo-requester'");
        accounts.saveDemoAccounts();
        assertEquals(demoPassword, new ApiSession(port, json).session().get("demoPassword").asString());
        assertEquals("REQUESTER", login("demo-requester", demoPassword).session().get("user").get("role").asString());
        assertEquals("SUPPORT", login("demo-support", demoPassword).session().get("user").get("role").asString());
    }

    @Test
    void demoAccountsRejectDisableRoleChangeAndPasswordReset() throws Exception {
        assertEquals(403, send("PATCH", "/api/accounts/demo-requester/enabled", Map.of("enabled", false)).statusCode());
        assertEquals(403, send("PATCH", "/api/accounts/demo-requester/role", Map.of("role", "SUPPORT")).statusCode());
        assertEquals(403, send("PUT", "/api/accounts/demo-support/password", Map.of("password", password())).statusCode());
        login("demo-support", demoPassword);
    }

    @Test
    void demoOwnerPasswordCannotBeReset() throws Exception {
        assertEquals(403, send("PUT", "/api/accounts/demo-owner/password", Map.of("password", password())).statusCode());
    }

    @Test
    void accountListMarksDemoAccountsLockedAndLeavesOutTheOwner() throws Exception {
        saveDemoOwner();
        assertEquals(0, read(send("GET", "/api/accounts?q=demo-owner", null)).get("items").size());
        JsonNode demo = read(send("GET", "/api/accounts?q=demo-support", null)).get("items").get(0);
        assertEquals("demo-support", demo.get("username").asString());
        assertTrue(demo.get("locked").asBoolean());

        String name = username();
        accounts.create(name, "REQUESTER", password());
        assertFalse(read(send("GET", "/api/accounts?q=" + name, null)).get("items").get(0).get("locked").asBoolean());
    }

    @Test
    void pageLoadResetsDemoDataLastResetOverAnHourAgo() throws Exception {
        saveDemoOwner();
        assertEquals(201, send("POST", "/api/requests", Map.of("title", "Visitor request", "description", "Old")).statusCode());
        jdbc.update("UPDATE demo_reset SET last_reset_at = now() - interval '61 minutes'");

        // The reset deletes the account this page load is signed in to.
        assertTrue(support.session().get("user").isNull());
        assertEquals(List.of("demo-owner", "demo-requester", "demo-support", "maria.santos", "tom.becker"),
                jdbc.queryForList("SELECT username FROM login_accounts ORDER BY username", String.class));
        assertEquals(10, jdbc.queryForObject("SELECT count(*) FROM service_requests", Integer.class));
        assertEquals(6, jdbc.queryForObject("SELECT count(first_response_at) FROM service_requests", Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM service_requests WHERE urgent AND respond_by < now()", Integer.class));
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM request_history "
                + "WHERE actor_username = 'system' AND actor_account_id IS NULL", Integer.class));
        // The other waiting samples aren't overdue, so the escalation job leaves them alone.
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM service_requests "
                + "WHERE status = 'NEW' AND NOT urgent AND respond_by > now() + interval '1 hour'", Integer.class));

        String name = username();
        accounts.create(name, "REQUESTER", password());
        support.session();
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM login_accounts WHERE username = ?", Integer.class, name));
    }

    @Test
    void demoResetWaitsForARequestChangeAndDeletesItsHistoryToo() throws Exception {
        saveDemoOwner();
        String id = json.readTree(send("POST", "/api/requests", Map.of("title", "Changing", "description", "Old")).body())
                .get("id").asString();
        jdbc.update("UPDATE demo_reset SET last_reset_at = now() - interval '61 minutes'");

        var pageLoad = transactions.execute(status -> {
            // What the escalation job does while it holds a request.
            jdbc.update("UPDATE service_requests SET urgent = TRUE WHERE id = ?::uuid", id);
            jdbc.update("INSERT INTO request_history (request_id, field, new_value) VALUES (?::uuid, 'URGENT', 'Yes')", id);
            var reset = CompletableFuture.supplyAsync(() -> {
                try {
                    return support.send("GET", "/api/session", null);
                } catch (Exception error) {
                    throw new CompletionException(error);
                }
            });
            while (!reset.isDone() && jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class) == 0) {
                Thread.onSpinWait();
            }
            return reset;
        });

        assertEquals(200, pageLoad.get(10, TimeUnit.SECONDS).statusCode());
    }

    @Test
    void commentOnARequestTheDemoResetDeletedGetsNotFound() throws Exception {
        String id = json.readTree(send("POST", "/api/requests", Map.of("title", "Reset away", "description", "Old")).body())
                .get("id").asString();

        var comment = transactions.execute(status -> {
            // What the demo reset holds while it deletes the requests.
            jdbc.execute("LOCK TABLE service_requests IN EXCLUSIVE MODE");
            var posted = CompletableFuture.supplyAsync(() -> {
                try {
                    return send("POST", "/api/requests/" + id + "/comments", Map.of("body", "Too late"));
                } catch (Exception error) {
                    throw new CompletionException(error);
                }
            });
            while (!posted.isDone() && jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class) == 0) {
                Thread.onSpinWait();
            }
            jdbc.update("DELETE FROM request_history WHERE request_id = ?::uuid", id);
            jdbc.update("DELETE FROM service_requests WHERE id = ?::uuid", id);
            return posted;
        });

        assertEquals(404, comment.get(10, TimeUnit.SECONDS).statusCode());
    }

    private void saveDemoOwner() {
        jdbc.update("""
                INSERT INTO login_accounts (id, username, password_hash, role) VALUES (?, 'demo-owner', ?, 'SUPPORT')
                ON CONFLICT (username) DO NOTHING
                """, UUID.randomUUID(), passwords.encode(password()));
    }

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        return support.send(method, path, body == null ? null : json.writeValueAsString(body));
    }

    private JsonNode read(HttpResponse<String> response) throws Exception {
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body());
    }

    private ApiSession login(String name, String password) throws Exception {
        var client = new ApiSession(port, json);
        assertEquals(204, client.login(name, password).statusCode());
        return client;
    }

    private String username() { return "user-" + UUID.randomUUID(); }

    private String password() { return UUID.randomUUID().toString(); }
}
