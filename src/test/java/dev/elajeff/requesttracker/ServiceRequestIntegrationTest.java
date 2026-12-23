package dev.elajeff.requesttracker;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import dev.elajeff.requesttracker.history.HistoryField;
import dev.elajeff.requesttracker.history.RequestHistoryRepository;
import dev.elajeff.requesttracker.staff.StaffService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServiceRequestIntegrationTest extends SupportApiTest {


    @Autowired
    private StaffService staff;

    @MockitoSpyBean
    private RequestHistoryRepository history;

    @Test
    void createdRequestCanBeRetrievedAndListed() throws Exception {
        String title = "Laptop access " + UUID.randomUUID();
        var created = support.send("POST", "/api/requests", json.writeValueAsString(
                Map.of("title", title, "description", "Set up access.", "priority", "HIGH")));
        assertEquals(201, created.statusCode(), created.body());
        var request = json.readTree(created.body());
        assertEquals(title, request.get("title").asString());
        assertEquals("Set up access.", request.get("description").asString());
        assertEquals("NEW", request.get("status").asString());
        assertEquals("HIGH", request.get("priority").asString());
        assertEquals(support.session().get("user").get("username").asString(), request.get("requester").asString());

        String path = "/api/requests/" + request.get("id").asString();
        assertEquals(request, read(support, path));
        assertEquals(List.of(request.get("id").asString()), ids(read(support, "/api/requests?q=" + title.replace(' ', '+'))));

        String blankTitle = "{\"title\":\"   \",\"description\":\"Valid\"}";
        assertEquals(400, support.send("POST", "/api/requests", blankTitle).statusCode());
        assertEquals(400, support.send("PUT", path, blankTitle).statusCode());
        assertEquals(404, support.send("GET", "/api/requests/" + UUID.randomUUID(), null).statusCode());
    }

    @Test
    void textWithANullCharacterIsRejected() throws Exception {
        String body = json.writeValueAsString(Map.of("title", "Null\0title", "description", "Details"));
        assertEquals(400, support.send("POST", "/api/requests", body).statusCode());
        assertEquals(400, support.send("GET", "/api/requests?q=%00", null).statusCode());
    }

    @Test
    void statusMovesForwardAndIsPersisted() throws Exception {
        String path = "/api/requests/" + create(support, "Status test");
        assertEquals(409, support.send("PATCH", path + "/status", "{\"status\":\"RESOLVED\"}").statusCode());
        for (String status : List.of("IN_PROGRESS", "RESOLVED")) {
            assertEquals(200, support.send("PATCH", path + "/status", "{\"status\":\"" + status + "\"}").statusCode());
            assertEquals(status, read(support, path).get("status").asString());
        }
        assertEquals(400, support.send("PATCH", path + "/status", "{\"status\":\"CLOSED\"}").statusCode());
        String missing = "/api/requests/" + UUID.randomUUID();
        assertEquals(404, support.send("PATCH", missing + "/status", "{\"status\":\"IN_PROGRESS\"}").statusCode());
        assertEquals(404, support.send("PATCH", missing + "/assignment", assignment(UUID.randomUUID())).statusCode());
    }

    @Test
    void historyRecordsChangesButNotNoOpsOrRejectedUpdates() throws Exception {
        String id = create(support, "Status test");
        UUID requestId = UUID.fromString(id);
        String path = "/api/requests/" + id;
        UUID alex = staff.create("Alex").id();
        assertEquals(200, support.send("PATCH", path + "/assignment", assignment(alex)).statusCode());
        assertEquals(200, support.send("PATCH", path + "/priority", "{\"priority\":\"HIGH\"}").statusCode());
        assertEquals(200, support.send("PATCH", path + "/status", "{\"status\":\"IN_PROGRESS\"}").statusCode());
        assertEquals(200, support.send("PUT", path, "{\"title\":\"Edited title\",\"description\":\"Edited details\"}").statusCode());
        assertEquals(6, historyCount(requestId));
        assertEquals(200, support.send("PATCH", path + "/assignment", assignment(alex)).statusCode());
        assertEquals(200, support.send("PATCH", path + "/priority", "{\"priority\":\"HIGH\"}").statusCode());
        assertEquals(200, support.send("PATCH", path + "/status", "{\"status\":\"IN_PROGRESS\"}").statusCode());
        assertEquals(200, support.send("PUT", path, "{\"title\":\"Edited title\",\"description\":\"Edited details\"}").statusCode());
        assertEquals(409, support.send("PATCH", path + "/status", "{\"status\":\"NEW\"}").statusCode());
        assertEquals(6, historyCount(requestId));
        HttpResponse<String> history = support.send("GET", path + "/history", null);
        assertEquals(200, history.statusCode());
        assertTrue(history.body().contains("\"field\":\"ASSIGNEE\""));
        var entries = json.readTree(history.body()).get("items");
        assertEquals("DESCRIPTION", entries.get(0).get("field").asString());
        assertEquals("Details", entries.get(0).get("oldValue").asString());
        assertEquals("Edited details", entries.get(0).get("newValue").asString());
        assertEquals("CREATED", entries.get(5).get("field").asString());
        assertEquals(404, support.send("GET", "/api/requests/" + UUID.randomUUID() + "/history", null).statusCode());
    }

    @Test
    void assignmentRollsBackWhenHistoryCannotBeWritten() throws Exception {
        UUID id = UUID.fromString(create(support, "Status test"));
        UUID alex = staff.create("Alex").id();
        doThrow(new IllegalStateException("History unavailable"))
                .when(history).recordChange(eq(id), eq(HistoryField.ASSIGNEE), isNull(), eq("Alex [" + alex + "]"), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        assertEquals(500, support.send("PATCH", "/api/requests/" + id + "/assignment", assignment(alex)).statusCode());
        assertTrue(read(support, "/api/requests/" + id).get("assignee").isNull());
        assertEquals(1, historyCount(id));
    }

    private int historyCount(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM request_history WHERE request_id = ?",
                Integer.class, id);
    }

    private String assignment(UUID id) {
        return "{\"staffId\":\"" + id + "\"}";
    }
}
