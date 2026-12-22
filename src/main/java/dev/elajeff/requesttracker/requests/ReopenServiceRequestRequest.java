package dev.elajeff.requesttracker.requests;

import jakarta.validation.constraints.Size;

public record ReopenServiceRequestRequest(
        @Size(max = 2000, message = "must be at most 2000 characters")
        String reason) {
}
