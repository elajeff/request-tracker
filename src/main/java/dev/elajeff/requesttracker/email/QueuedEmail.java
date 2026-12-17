package dev.elajeff.requesttracker.email;

record QueuedEmail(long id, String recipient, String subject, String body, int attempts) {
}
