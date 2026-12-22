package dev.elajeff.requesttracker.staff;

import java.util.UUID;

public record SupportStaff(UUID id, String name, boolean active) {
    /** How the request history stores a person. Names are not unique, so the ID goes with it. */
    public static String historyLabel(String name, UUID id) {
        return id == null ? null : name + " [" + id + "]";
    }
}
