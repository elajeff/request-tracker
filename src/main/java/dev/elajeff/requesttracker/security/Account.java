package dev.elajeff.requesttracker.security;

import java.util.UUID;

public record Account(UUID id, String username, AccountRole role, boolean enabled, String email) {
    public boolean support() {
        return role == AccountRole.SUPPORT;
    }
}
