package dev.elajeff.requesttracker.requests;

import java.util.UUID;
import jakarta.validation.constraints.AssertTrue;

public record UpdateServiceRequestAssignmentRequest(
        UUID staffId, Boolean unassign, Original original) {
    @AssertTrue(message = "Provide either staffId or unassign: true")
    public boolean isSelectionValid() {
        return (staffId != null && !Boolean.TRUE.equals(unassign))
                || (staffId == null && Boolean.TRUE.equals(unassign));
    }

    record Original(UUID staffId) {}
}
