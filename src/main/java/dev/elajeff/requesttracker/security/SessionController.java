package dev.elajeff.requesttracker.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SessionController {
    private final CurrentAccount current;
    private final String demoPassword;

    public SessionController(CurrentAccount current, @Value("${demo.password:}") String demoPassword) {
        this.current = current;
        this.demoPassword = demoPassword;
    }

    @GetMapping("/api/session")
    SessionView session(Authentication authentication, CsrfToken csrf) {
        return new SessionView(authentication == null ? null : current.required(), csrf.getToken(), csrf.getHeaderName(),
                demoPassword.isEmpty() ? null : demoPassword);
    }

    record SessionView(Account user, String csrfToken, String csrfHeaderName, String demoPassword) {}
}
