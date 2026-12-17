package dev.elajeff.requesttracker.requests;

import java.time.Instant;
import java.util.UUID;

public record ServiceRequest(
        UUID id,
        String title,
        String description,
        ServiceRequestStatus status,
        ServiceRequestPriority priority,
        Instant createdAt,
        Instant respondBy,
        Instant firstResponseAt,
        boolean urgent,
        String assignee,
        UUID assigneeId,
        Boolean assigneeActive,
        String requester) {
}
