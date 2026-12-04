package dev.elajeff.requesttracker.security;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

public record AccountPage(List<Item> items, String nextCursor) {
    // Locked accounts reject role changes, enable/disable and password resets.
    public record Item(@JsonUnwrapped Account account, boolean locked) {}
}
