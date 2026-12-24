package dev.elajeff.requesttracker;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

class StaffIntegrationTest extends SupportApiTest {
    @Test
    void directorySupportsCreateRenameDeactivateReactivateWithoutMergingNames() throws Exception {
        JsonNode first = staff("  Support Person  ");
        String id = first.get("id").asString();
        assertEquals("Support Person", first.get("name").asString());
        assertTrue(first.get("active").asBoolean());
        assertNotEquals(id, staff("Support Person").get("id").asString());
        assertEquals("Renamed Person", ok("PUT", "/api/staff/" + id,
                Map.of("name", "Renamed Person"), 200).get("name").asString());
        assertFalse(active(id, false).get("active").asBoolean());
        assertTrue(active(id, true).get("active").asBoolean());
        assertEquals(405, send("DELETE", "/api/staff/" + id, null).statusCode());
        for (Object body : List.of(Map.of("name", " "), Map.of("name", "x".repeat(121)), Map.of())) {
            assertEquals(400, send("POST", "/api/staff", body).statusCode());
            assertEquals(400, send("PUT", "/api/staff/" + id, body).statusCode());
        }
        assertEquals(400, send("PATCH", "/api/staff/" + id + "/active", Map.of()).statusCode());
        assertEquals(404, send("PUT", "/api/staff/" + UUID.randomUUID(), Map.of("name", "Missing")).statusCode());
        assertEquals(404, send("PATCH", "/api/staff/" + UUID.randomUUID() + "/active", Map.of("active", false)).statusCode());
        UUID blank = UUID.randomUUID();
        jdbc.update("INSERT INTO support_staff (id,name,active) VALUES (?, ' ', false)", blank);
        assertEquals(409, send("PATCH", "/api/staff/" + blank + "/active", Map.of("active", true)).statusCode());
        String token = UUID.randomUUID().toString();
        // New on every run, keeping the order: Adams has the highest ID and the two Smiths differ at the end.
        String middle = UUID.randomUUID().toString().substring(8, 35);
        UUID adams = UUID.fromString("ffffffff" + middle + "0");
        UUID smithOne = UUID.fromString("00000000" + middle + "1");
        UUID smithTwo = UUID.fromString("00000000" + middle + "2");
        UUID adler = UUID.fromString("00000000" + middle + "3");
        jdbc.update("INSERT INTO support_staff (id,name) VALUES (?,?), (?,?), (?,?), (?,?)",
                smithTwo, token + " Smith, Jr", adams, token + " Adams", smithOne, token + " Smith, Jr",
                adler, token + " adler");
        assertEquals(List.of(adams, adler, smithOne, smithTwo).stream().map(UUID::toString).toList(),
                allIds(support, "/api/staff?limit=1&q=" + token));
        assertEquals(400, send("GET", "/api/staff?limit=0", null).statusCode());
        assertEquals(400, send("GET", "/api/staff?cursor=bad", null).statusCode());
    }

    @Test
    void inactiveStaffKeepAssignmentsButCannotReceiveNewOnes() throws Exception {
        String person = staff("Inactive staff").get("id").asString();
        String assigned = request("Assigned");
        String other = request("Other");
        assign(assigned, person, 200);
        active(person, false);
        long historyBefore = historyCount(assigned);
        JsonNode retained = ok("GET", "/api/requests/" + assigned, null, 200);
        assertEquals(person, retained.get("assigneeId").asString());
        assertFalse(retained.get("assigneeActive").asBoolean());
        assign(assigned, person, 200);
        assertEquals(historyBefore, historyCount(assigned));
        assign(other, person, 409);
        assertTrue(ok("GET", "/api/requests/" + other, null, 200).get("assigneeId").isNull());
        assertEquals(1, historyCount(other));
        String replacement = staff("Replacement").get("id").asString();
        assign(assigned, replacement, 200);
        active(replacement, false);
        assertTrue(ok("PATCH", "/api/requests/" + assigned + "/assignment",
                Map.of("unassign", true), 200).get("assigneeId").isNull());
        active(person, true);
        assign(other, person, 200);
        assign(other, UUID.randomUUID().toString(), 404);
        for (Object body : List.of(Map.of(), Map.of("unassign", false),
                Map.of("staffId", person, "unassign", true), Map.of("staffId", "bad"))) {
            assertEquals(400, send("PATCH", "/api/requests/" + other + "/assignment", body).statusCode());
        }
    }

    @Test
    void assignmentAndPriorityFromAnOlderCardDoNotOverwriteAnotherChange() throws Exception {
        String first = staff("First pick").get("id").asString();
        String second = staff("Second pick").get("id").asString();
        String path = "/api/requests/" + request("Changed by two people");
        String nobody = "{\"staffId\":\"%s\",\"original\":{\"staffId\":null}}";
        assertEquals(200, support.send("PATCH", path + "/assignment", nobody.formatted(first)).statusCode());
        assertEquals(200, support.send("PATCH", path + "/assignment", nobody.formatted(first)).statusCode());
        assertEquals(409, support.send("PATCH", path + "/assignment", nobody.formatted(second)).statusCode());

        Map<String, Object> medium = Map.of("priority", "MEDIUM");
        ok("PATCH", path + "/priority", Map.of("priority", "HIGH", "original", medium), 200);
        ok("PATCH", path + "/priority", Map.of("priority", "HIGH", "original", medium), 200);
        ok("PATCH", path + "/priority", Map.of("priority", "LOW", "original", medium), 409);

        JsonNode current = ok("GET", path, null, 200);
        assertEquals(first, current.get("assigneeId").asString());
        assertEquals("HIGH", current.get("priority").asString());
        ok("PATCH", path + "/assignment", Map.of("staffId", second, "original", Map.of("staffId", first)), 200);
    }

    @Test
    void deactivationAndReactivationAreRecordedOnUnresolvedRequestsOfThatPerson() throws Exception {
        String person = staff("Leaving staff").get("id").asString();
        String open = request("Still open");
        String resolved = request("Finished");
        String someoneElses = request("Someone else's");
        assign(open, person, 200);
        assign(resolved, person, 200);
        assign(someoneElses, staff("Staying staff").get("id").asString(), 200);
        for (String status : List.of("IN_PROGRESS", "RESOLVED")) {
            ok("PATCH", "/api/requests/" + resolved + "/status", Map.of("status", status), 200);
        }
        long resolvedBefore = historyCount(resolved);
        long otherBefore = historyCount(someoneElses);

        active(person, false);
        active(person, false);
        active(person, true);

        JsonNode entries = history(open).get("items");
        assertEquals("REACTIVATED", entries.get(0).get("newValue").asString());
        assertEquals("STAFF", entries.get(1).get("field").asString());
        assertEquals("Leaving staff [" + person + "]", entries.get(1).get("oldValue").asString());
        assertEquals("DEACTIVATED", entries.get(1).get("newValue").asString());
        assertTrue(entries.get(1).get("actorUsername").asString().startsWith("user-"));
        assertEquals("ASSIGNEE", entries.get(2).get("field").asString());
        assertEquals(resolvedBefore, historyCount(resolved));
        assertEquals(otherBefore, historyCount(someoneElses));
    }

    @Test
    void assignmentHistoryKeepsNamesAndIdsAtTheTimeOfEachChange() throws Exception {
        String person = staff("Original name").get("id").asString();
        String request = request("Historical snapshots");
        assign(request, person, 200);
        JsonNode original = history(request);
        assertEquals("Original name [" + person + "]", original.get("items").get(0).get("newValue").asString());
        ok("PUT", "/api/staff/" + person, Map.of("name", "Renamed staff"), 200);
        assertEquals("Renamed staff", ok("GET", "/api/requests/" + request, null, 200).get("assignee").asString());
        ok("PUT", "/api/staff/" + person, Map.of("name", "Renamed staff"), 200);
        JsonNode afterRename = history(request).get("items");
        assertEquals("STAFF", afterRename.get(0).get("field").asString());
        assertEquals("Original name [" + person + "]", afterRename.get(0).get("oldValue").asString());
        assertEquals("Renamed staff [" + person + "]", afterRename.get(0).get("newValue").asString());
        assertEquals(original.get("items").get(0), afterRename.get(1));
        String sameName = staff("Renamed staff").get("id").asString();
        assign(request, sameName, 200);
        JsonNode change = history(request).get("items").get(0);
        assertEquals("Renamed staff [" + person + "]", change.get("oldValue").asString());
        assertEquals("Renamed staff [" + sameName + "]", change.get("newValue").asString());
        assertEquals(4, historyCount(request));
    }

    @Test
    void assignmentThatWaitsForAnotherRecordsTheNameItReplaced() throws Exception {
        String first = staff("First pick").get("id").asString();
        String second = staff("Second pick").get("id").asString();
        String request = request("Assigned twice at once");

        var waiting = transactions.execute(status -> {
            jdbc.update("UPDATE service_requests SET assignee_id = ?::uuid WHERE id = ?::uuid", first, request);
            return sendUntilBlocked(support, "PATCH", "/api/requests/" + request + "/assignment",
                    json.writeValueAsString(Map.of("staffId", second)));
        });

        assertEquals(200, waiting.get(10, TimeUnit.SECONDS).statusCode());
        assertEquals("First pick [" + first + "]", history(request).get("items").get(0).get("oldValue").asString());
    }

    @Test
    void startingARequestDoesNotWaitForARenameOfItsAssignee() throws Exception {
        String person = staff("Being renamed").get("id").asString();
        String request = request("Started during a rename");
        assign(request, person, 200);

        transactions.executeWithoutResult(status -> {
            jdbc.queryForList("SELECT id FROM support_staff WHERE id = ?::uuid FOR UPDATE", person);
            assertTrue(sendUntilBlocked(support, "PATCH", "/api/requests/" + request + "/status",
                    "{\"status\":\"IN_PROGRESS\"}").isDone());
        });

        assertFalse(ok("GET", "/api/requests/" + request, null, 200).get("firstResponseAt").isNull());
    }

    @Test
    void staffAndUnassignedFiltersCombineWithSearchAndStablePagination() throws Exception {
        String query = UUID.randomUUID().toString();
        String person = staff("Filter staff").get("id").asString();
        String sameName = staff("Filter staff").get("id").asString();
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            String id = request(query);
            assign(id, person, 200);
            jdbc.update("UPDATE service_requests SET created_at = '2026-01-01' WHERE id = ?::uuid", id);
            expected.add(id);
        }
        expected.sort(java.util.Comparator.reverseOrder());
        String unassigned = request(query);
        assign(request(query), sameName, 200);
        assign(request("Outside search"), person, 200);
        active(person, false);
        String path = "/api/requests?q=" + query + "&staffId=" + person + "&limit=2";
        JsonNode first = ok("GET", path, null, 200);
        assertEquals(expected.subList(0, 2), ids(first));
        JsonNode last = ok("GET", path + "&cursor=" + first.get("nextCursor").asString(), null, 200);
        assertEquals(expected.subList(2, 3), ids(last));
        assertTrue(last.get("nextCursor").isNull());
        assertEquals(List.of(unassigned), ids(ok("GET", "/api/requests?q=" + query + "&unassigned=true", null, 200)));
        assertEquals(400, send("GET", "/api/requests?staffId=bad", null).statusCode());
        assertEquals(400, send("GET", path + "&unassigned=true", null).statusCode());
        assertEquals(0, ok("GET", "/api/requests?staffId=" + UUID.randomUUID(), null, 200).get("items").size());
    }

    private JsonNode staff(String name) throws Exception { return ok("POST", "/api/staff", Map.of("name", name), 201); }
    private JsonNode active(String id, boolean active) throws Exception {
        return ok("PATCH", "/api/staff/" + id + "/active", Map.of("active", active), 200);
    }
    private String request(String title) throws Exception {
        return ok("POST", "/api/requests", Map.of("title", title, "description", "Staff workflow test"), 201).get("id").asString();
    }
    private void assign(String id, String staffId, int status) throws Exception {
        ok("PATCH", "/api/requests/" + id + "/assignment", Map.of("staffId", staffId), status);
    }
    private JsonNode history(String id) throws Exception { return ok("GET", "/api/requests/" + id + "/history", null, 200); }
    private long historyCount(String id) { return jdbc.queryForObject("SELECT count(*) FROM request_history WHERE request_id=?::uuid", Long.class, id); }
    private JsonNode ok(String method, String path, Object body, int status) throws Exception {
        HttpResponse<String> response = send(method, path, body);
        assertEquals(status, response.statusCode(), response.body());
        return json.readTree(response.body());
    }
}
