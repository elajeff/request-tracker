package dev.elajeff.requesttracker;

import org.junit.jupiter.api.BeforeEach;

abstract class SupportApiTest extends RequestApiTest {
    protected ApiSession support;

    @BeforeEach
    void supportSession() throws Exception {
        support = account("SUPPORT");
    }
}
