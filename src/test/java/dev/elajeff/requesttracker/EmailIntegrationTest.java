package dev.elajeff.requesttracker;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import dev.elajeff.requesttracker.email.EmailSender;
import dev.elajeff.requesttracker.security.AccountAdministration;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

// Nothing listens on port 1, so no email leaves the tests.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.servlet.session.cookie.secure=false", "spring.mail.host=127.0.0.1",
                "spring.mail.port=1",
                // The tests run the sender themselves.
                "mail.send-delay=PT1H"})
class EmailIntegrationTest extends SupportApiTest {
    @Value("${local.server.port}") private int port;
    @Autowired private JsonMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AccountAdministration accounts;
    @Autowired private EmailSender sender;
    @Autowired private TransactionTemplate transactions;
    @MockitoSpyBean private JavaMailSenderImpl mail;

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

    @Test
    void failedEmailsAreRetriedThenGivenUp() throws Exception {
        String id = queueFirstInLine();
        for (int minutes : new int[] {1, 5, 30, 120}) {
            sender.sendDue();
            assertEquals(minutes, jdbc.queryForObject("SELECT round(extract(epoch FROM next_attempt_at - now()) / 60) "
                    + "FROM email_outbox WHERE request_id = ?::uuid AND failed_at IS NULL", Integer.class, id));
            dueFirst(id);
        }
        sender.sendDue();
        assertEquals(5, jdbc.queryForObject("SELECT attempts FROM email_outbox "
                + "WHERE request_id = ?::uuid AND failed_at IS NOT NULL", Integer.class, id));
        // Health leaves the mail server out, which is down here.
        assertEquals(200, support.send("GET", "/actuator/health", null).statusCode());
    }

    @Test
    void sentEmailsLeaveTheQueueAndLockedOnesAreSkipped() throws Exception {
        doNothing().when(mail).send(any(SimpleMailMessage.class));
        String id = queueFirstInLine();
        transactions.executeWithoutResult(status -> {
            jdbc.queryForList("SELECT id FROM email_outbox WHERE request_id = ?::uuid FOR UPDATE", id);
            assertDoesNotThrow(() -> CompletableFuture.runAsync(sender::sendDue).get(10, TimeUnit.SECONDS));
            assertEquals(1, queued(id).size());
        });
        verify(mail, never()).send(any(SimpleMailMessage.class));

        sender.sendDue();

        var message = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(message.capture());
        assertEquals("owner@example.com", message.getValue().getTo()[0]);
        assertEquals("request-tracker@localhost", message.getValue().getFrom());
        assertTrue(message.getValue().getText().contains("On it"), message.getValue().getText());
        assertEquals(List.of(), queued(id));
    }

    private String queueFirstInLine() throws Exception {
        String id = create(requester("user-" + UUID.randomUUID(), "owner@example.com"), "Printer");
        assertEquals(201, support.send("POST", "/api/requests/" + id + "/comments", "{\"body\":\"On it\"}").statusCode());
        dueFirst(id);
        return id;
    }

    // Ahead of anything an earlier run left in the queue.
    private void dueFirst(String requestId) {
        jdbc.update("UPDATE email_outbox SET next_attempt_at = 'epoch' WHERE request_id = ?::uuid", requestId);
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
