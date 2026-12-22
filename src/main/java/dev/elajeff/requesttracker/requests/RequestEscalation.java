package dev.elajeff.requesttracker.requests;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import dev.elajeff.requesttracker.history.HistoryField;
import dev.elajeff.requesttracker.history.RequestHistoryRepository;
import dev.elajeff.requesttracker.security.AccountAdministration;

/**
 * Raises requests that support hasn't answered by their respond-by time: one priority step for each missed
 * window, then urgent. Every backend runs it, and skips requests another transaction has locked until the
 * next run.
 */
@Component
// Account commands start without a web server and shouldn't change requests.
@ConditionalOnWebApplication
public class RequestEscalation {
    // Keeps the locks short when a backlog has built up. The rest wait for the next run.
    private static final int REQUESTS_PER_RUN = 100;

    private final ServiceRequestRepository repository;
    private final RequestHistoryRepository history;
    private final AtomicInteger urgentRequests;

    public RequestEscalation(ServiceRequestRepository repository, RequestHistoryRepository history,
            MeterRegistry meters) {
        this.repository = repository;
        this.history = history;
        this.urgentRequests = meters.gauge("service.requests.urgent", new AtomicInteger());
    }

    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    @Transactional
    public void escalateOverdue() {
        for (ServiceRequest request : repository.findOverdueForUpdate(REQUESTS_PER_RUN)) {
            if (request.priority() == ServiceRequestPriority.HIGH) {
                repository.markUrgent(request.id());
                history.recordChange(request.id(), HistoryField.URGENT, "No", "Yes",
                        null, AccountAdministration.SYSTEM_USERNAME);
            } else {
                ServiceRequestPriority raised = request.priority() == ServiceRequestPriority.LOW
                        ? ServiceRequestPriority.MEDIUM : ServiceRequestPriority.HIGH;
                // Starts a new respond-by window, see V10.
                repository.updatePriority(request.id(), raised);
                history.recordChange(request.id(), HistoryField.PRIORITY, request.priority().name(), raised.name(),
                        null, AccountAdministration.SYSTEM_USERNAME);
            }
        }
        urgentRequests.set(repository.countUrgent());
    }
}
