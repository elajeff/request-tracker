package dev.elajeff.requesttracker;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import dev.elajeff.requesttracker.security.AccountAdministration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

abstract class RequestApiTest {
    @Value("${local.server.port}") protected int port;
    @Autowired protected AccountAdministration accounts;
    @Autowired protected JsonMapper json;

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

    protected String username() { return "user-" + UUID.randomUUID(); }
}
