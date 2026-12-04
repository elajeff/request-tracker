package dev.elajeff.requesttracker.demo;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.filter.OncePerRequestFilter;

import dev.elajeff.requesttracker.security.AccountAdministration;

/**
 * In demo mode, puts the sample data back at startup and on page load once the last reset is over an
 * hour old. It runs ahead of Spring Session, so a visitor whose account is deleted loads as signed out.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class DemoReset extends OncePerRequestFilter {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final AccountAdministration administration;
    private final String demoPassword;
    private final String demoOwner;

    public DemoReset(JdbcTemplate jdbc, TransactionTemplate transactions, AccountAdministration administration,
            @Value("${demo.password:}") String demoPassword, @Value("${demo.owner:}") String demoOwner) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.administration = administration;
        this.demoPassword = demoPassword;
        this.demoOwner = demoOwner;
    }

    @EventListener(ApplicationReadyEvent.class)
    void resetIfDue() {
        if (demoPassword.isEmpty()) return;
        // Not @Transactional: a CGLIB proxy would break the final methods of the filter base class.
        transactions.executeWithoutResult(status -> {
            // The updated row stays locked until commit, so a second caller waits and then finds nothing due.
            int due = jdbc.update(
                    "UPDATE demo_reset SET last_reset_at = now() WHERE last_reset_at <= now() - interval '1 hour'");
            if (due == 0) return;
            // The samples need the demo accounts, and this can run before AccountAdministration's startup listener.
            administration.saveDemoAccounts();
            jdbc.queryForObject("SELECT set_config('demo.owner_name', ?, true)", String.class, demoOwner);
            new ResourceDatabasePopulator(new ClassPathResource("demo/reset.sql")).execute(jdbc.getDataSource());
        });
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getMethod().equals("GET") || !request.getRequestURI().equals("/api/session");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        resetIfDue();
        chain.doFilter(request, response);
    }
}
