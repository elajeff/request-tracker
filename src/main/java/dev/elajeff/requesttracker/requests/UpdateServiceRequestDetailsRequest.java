package dev.elajeff.requesttracker.requests;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record UpdateServiceRequestDetailsRequest(
        @NotBlank
        @Size(max = 120, message = "must be at most 120 characters")
        String title,

        @NotBlank
        @Size(max = 2000, message = "must be at most 2000 characters")
        String description,

        @Valid
        Original original) {

    record Original(@NotNull String title, @NotNull String description) {}
}
