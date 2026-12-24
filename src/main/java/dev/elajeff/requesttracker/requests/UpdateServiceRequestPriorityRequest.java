package dev.elajeff.requesttracker.requests;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

public record UpdateServiceRequestPriorityRequest(
        @NotNull(message = "priority is required")
        ServiceRequestPriority priority,

        @Valid
        Original original) {

    record Original(@NotNull ServiceRequestPriority priority) {}
}
