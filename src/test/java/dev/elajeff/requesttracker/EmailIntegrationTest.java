package dev.elajeff.requesttracker;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import dev.elajeff.requesttracker.security.AccountAdministration;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

// Nothing listens on port 1, so no email leaves the tests.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.servlet.session.cookie.secure=false", "spring.mail.host=127.0.0.1",
                "spring.mail.port=1"})
class EmailIntegrationTest extends SupportApiTest {
    @Value("${local.server.port}") private int port;
    @Autowired private JsonMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AccountAdministration accounts;

    @Test
    void supportChangesQueueAnEmailForTheOwner() throws Exception {
        String name = "user-" + UUID.randomUUID();
        var owner = requester(name, "owner@example.com");
        String id = create(owner, "Printer\\r\\nBcc: someone@example.com");
        assertEquals(201, owner.send("POST", "/api/requests/" + id + "/comments", "{\"body\":\"Any news?\"}").statusCode());
        assertEquals(List.of(), queued(id));

        assertEquals(200, support.send("PATCH", "/api/requests/" + id + "/status", "{\"status\":\"IN_PROGRESS\"}").statusCode());
        assertEquals(201, support.send("POST", "/api/requests/" + id + "/comments", "{\"body\":\"On it\"}").statusCode());

        String email = "owner@example.com Update on your request: Printer Bcc: someone@example.com";
        assertEquals(List.of(email, email), queued(id));

        // What a demo reset from before the outbox deletes.
        jdbc.update("DELETE FROM request_comments WHERE request_id = ?::uuid", id);
        jdbc.update("DELETE FROM request_history WHERE request_id = ?::uuid", id);
        assertEquals(1, jdbc.update("DELETE FROM service_requests WHERE id = ?::uuid", id));
    }

    @Test
    void ownersWithoutAnAddressOrDisabledGetNoEmail() throws Exception {
        String withoutAddress = create(requester("user-" + UUID.randomUUID(), null), "No address");
        String name = "user-" + UUID.randomUUID();
        String disabled = create(requester(name, "disabled@example.com"), "Disabled owner");
        accounts.setEnabled(name, false);
        for (String id : List.of(withoutAddress, disabled)) {
            assertEquals(201, support.send("POST", "/api/requests/" + id + "/comments", "{\"body\":\"On it\"}").statusCode());
            assertEquals(List.of(), queued(id));
        }
    }

    private ApiSession requester(String name, String email) throws Exception {
        String password = UUID.randomUUID().toString();
        accounts.create(name, "REQUESTER", password, email);
        var client = new ApiSession(port, json);
        assertEquals(204, client.login(name, password).statusCode());
        return client;
    }

    private String create(ApiSession owner, String title) throws Exception {
        var created = owner.send("POST", "/api/requests",
                "{\"title\":\"" + title + "\",\"description\":\"Details\"}");
        assertEquals(201, created.statusCode(), created.body());
        return json.readTree(created.body()).get("id").asString();
    }

    private List<String> queued(String requestId) {
        return jdbc.queryForList("SELECT recipient || ' ' || subject FROM email_outbox WHERE request_id = ?::uuid",
                String.class, requestId);
    }
}
