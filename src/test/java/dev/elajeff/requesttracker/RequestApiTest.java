package dev.elajeff.requesttracker;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import dev.elajeff.requesttracker.security.AccountAdministration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = "server.servlet.session.cookie.secure=false")
abstract class RequestApiTest {
    @Value("${local.server.port}") protected int port;
    @Autowired protected AccountAdministration accounts;
    @Autowired protected JsonMapper json;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected TransactionTemplate transactions;

    protected ApiSession account(String role) throws Exception {
        String name = username();
        String password = UUID.randomUUID().toString();
        accounts.create(name, role, password);
        return login(name, password);
    }

    protected ApiSession login(String name, String password) throws Exception {
        var client = new ApiSession(port, json);
        assertEquals(204, client.login(name, password).statusCode());
        return client;
    }

    protected String create(ApiSession client, String title) throws Exception {
        var response = client.send("POST", "/api/requests", json.writeValueAsString(Map.of("title", title, "description", "Details")));
        assertEquals(201, response.statusCode(), response.body());
        return json.readTree(response.body()).get("id").asString();
    }

    protected JsonNode read(ApiSession client, String path) throws Exception {
        var response = client.send("GET", path, null);
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body());
    }

    protected List<String> ids(JsonNode page) {
        return page.get("items").valueStream().map(item -> item.get("id").asString()).toList();
    }

    /** The IDs on every page of a list. The path needs a query string for the cursor to go after. */
    protected List<String> allIds(ApiSession client, String path) throws Exception {
        List<String> found = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode page = read(client, path + (cursor == null ? "" : "&cursor=" + cursor));
            found.addAll(ids(page));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
        } while (cursor != null);
        return found;
    }

    /** Sends a request on another thread and returns once it waits for a lock this transaction holds. */
    protected CompletableFuture<HttpResponse<String>> sendUntilBlocked(ApiSession client, String method, String path, String body) {
        var response = CompletableFuture.supplyAsync(() -> {
            try {
                return client.send(method, path, body);
            } catch (Exception error) {
                throw new CompletionException(error);
            }
        });
        while (!response.isDone() && jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class) == 0) {
            Thread.onSpinWait();
        }
        return response;
    }

    protected String username() { return "user-" + UUID.randomUUID(); }
}
