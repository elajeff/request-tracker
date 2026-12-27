package dev.elajeff.requesttracker.security;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

// Locked accounts reject email and role changes, enable/disable and password resets.
public record AccountListItem(@JsonUnwrapped Account account, boolean locked) {}
