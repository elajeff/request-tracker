package dev.elajeff.requesttracker;

import java.net.http.HttpResponse;

import org.junit.jupiter.api.BeforeEach;

abstract class SupportApiTest extends RequestApiTest {
    protected ApiSession support;

    @BeforeEach
    void supportSession() throws Exception {
        support = account("SUPPORT");
    }

    protected HttpResponse<String> send(String method, String path, Object body) throws Exception {
        return support.send(method, path, body == null ? null : json.writeValueAsString(body));
    }
}
