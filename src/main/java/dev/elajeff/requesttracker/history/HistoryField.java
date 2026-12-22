package dev.elajeff.requesttracker.history;

/** What a history entry is about. The request_history_field_check constraint has to allow each name. */
public enum HistoryField {
    CREATED,
    TITLE,
    DESCRIPTION,
    STATUS,
    PRIORITY,
    ASSIGNEE,
    URGENT,
    STAFF
}
