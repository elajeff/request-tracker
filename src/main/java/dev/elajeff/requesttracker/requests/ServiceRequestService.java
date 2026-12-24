package dev.elajeff.requesttracker.requests;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import dev.elajeff.requesttracker.Page;
import dev.elajeff.requesttracker.PageLimit;
import dev.elajeff.requesttracker.email.EmailOutbox;
import dev.elajeff.requesttracker.history.HistoryField;
import dev.elajeff.requesttracker.history.RequestHistoryEntry;
import dev.elajeff.requesttracker.history.RequestHistoryRepository;
import dev.elajeff.requesttracker.security.Account;
import dev.elajeff.requesttracker.security.CurrentAccount;
import dev.elajeff.requesttracker.staff.StaffService;
import dev.elajeff.requesttracker.staff.SupportStaff;

@Service
public class ServiceRequestService {

    private final ServiceRequestRepository repository;
    private final RequestHistoryRepository history;
    private final StaffService staffService;
    private final CurrentAccount currentAccount;
    private final EmailOutbox emails;

    public ServiceRequestService(ServiceRequestRepository repository, RequestHistoryRepository history,
            StaffService staffService, CurrentAccount currentAccount, EmailOutbox emails) {
        this.repository = repository;
        this.history = history;
        this.staffService = staffService;
        this.currentAccount = currentAccount;
        this.emails = emails;
    }

    @Transactional
    public ServiceRequest create(String title, String description, ServiceRequestPriority priority) {
        ServiceRequestPriority selectedPriority = priority == null ? ServiceRequestPriority.MEDIUM : priority;
        Account account = currentAccount.required();
        if (!account.support() && selectedPriority != ServiceRequestPriority.MEDIUM) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only support may set priority");
        }
        ServiceRequest created = repository.create(title.strip(), description.strip(), selectedPriority, account.id());
        recordChange(account, created.id(), HistoryField.CREATED, null, created.title());
        return created;
    }

    public RequestQueuePage findPage(String query, String cursor, int limit, UUID staffId, boolean unassigned,
            ServiceRequestStatus status, boolean urgentOnly) {
        PageLimit.validate(limit);
        if (staffId != null && unassigned) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose staffId or unassigned, not both");
        }
        QueueCursor after = cursor == null ? null : QueueCursor.decode(cursor);
        UUID owner = ownerScope(currentAccount.required());
        // Cards show a request's ID as "#3FA10C6E". The stored ID has no "#".
        String text = query.strip().replaceFirst("^#([0-9a-fA-F]{8})$", "$1");
        List<ServiceRequest> rows = repository.findPage(text, staffId, unassigned, status, urgentOnly, after,
                limit + 1, owner);
        Page<ServiceRequest> page = Page.of(rows, limit, last -> QueueCursor.after(last).encode());
        return new RequestQueuePage(page.items(), page.nextCursor(), repository.counts(owner));
    }

    public ServiceRequest findById(UUID id) {
        return findVisible(currentAccount.required(), id);
    }

    @Transactional
    public ServiceRequest updateDetails(UUID id, String title, String description,
            UpdateServiceRequestDetailsRequest.Original original) {
        Account account = currentAccount.required();
        ServiceRequest current = findForUpdate(account, id);
        if (!account.support() && current.status() != ServiceRequestStatus.NEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Requesters may edit details only while a request is NEW");
        }
        String newTitle = title.strip();
        String newDescription = description.strip();
        if (current.title().equals(newTitle) && current.description().equals(newDescription)) {
            return current;
        }
        if (original != null && (!current.title().equals(original.title())
                || !current.description().equals(original.description()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Request details changed. Copy your edits, cancel, then refresh and reopen the editor.");
        }
        repository.updateDetails(id, newTitle, newDescription);
        recordChange(account, id, HistoryField.TITLE, current.title(), newTitle);
        recordChange(account, id, HistoryField.DESCRIPTION, current.description(), newDescription);
        return findVisible(account, id);
    }

    @Transactional
    public ServiceRequest updateStatus(UUID id, ServiceRequestStatus status) {
        Account account = currentAccount.required();
        ServiceRequest current = findForUpdate(account, id);
        if (current.status() == status) {
            return current;
        }
        boolean allowed = switch (current.status()) {
            case NEW -> status == ServiceRequestStatus.IN_PROGRESS;
            case IN_PROGRESS -> status == ServiceRequestStatus.RESOLVED;
            case RESOLVED -> false;
        };
        if (!allowed) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cannot change status from " + current.status() + " to " + status);
        }
        repository.updateStatus(id, status);
        // Only support reaches this, see SecurityConfiguration.
        if (current.status() == ServiceRequestStatus.NEW) {
            repository.recordFirstResponse(id);
        }
        recordChange(account, id, HistoryField.STATUS, current.status().name(), status.name());
        emails.queueForOwner(id, account.id(), current.title(), "Support changed your request \"" + current.title()
                + "\" to " + status.name().replace('_', ' ').toLowerCase(Locale.ROOT) + ".\n\nRequest ID: " + id);
        return findVisible(account, id);
    }

    @Transactional
    public ServiceRequest reopen(UUID id, String reason) {
        Account account = currentAccount.required();
        ServiceRequest current = findForUpdate(account, id);
        if (current.status() != ServiceRequestStatus.RESOLVED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a resolved request can be reopened");
        }
        boolean explained = reason != null && !reason.isBlank();
        // Added before reopening, because a support comment counts as the first response.
        if (explained) {
            repository.addComment(id, reason.strip(), account.id(), account.username());
        }
        repository.reopen(id);
        recordChange(account, id, HistoryField.STATUS, current.status().name(), ServiceRequestStatus.NEW.name());
        emails.queueForOwner(id, account.id(), current.title(), "Support reopened your request \"" + current.title()
                + "\"" + (explained ? ":\n\n" + reason.strip() : ".") + "\n\nRequest ID: " + id);
        return findVisible(account, id);
    }

    @Transactional
    public ServiceRequest updatePriority(UUID id, ServiceRequestPriority priority,
            UpdateServiceRequestPriorityRequest.Original original) {
        Account account = currentAccount.required();
        ServiceRequest current = findForUpdate(account, id);
        if (current.priority() == priority) {
            return current;
        }
        if (original != null && current.priority() != original.priority()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The priority was changed in the meantime. Save again to replace it.");
        }
        repository.updatePriority(id, priority);
        recordChange(account, id, HistoryField.PRIORITY, current.priority().name(), priority.name());
        return findVisible(account, id);
    }

    @Transactional
    public ServiceRequest updateAssignment(UUID id, UUID staffId,
            UpdateServiceRequestAssignmentRequest.Original original) {
        Account account = currentAccount.required();
        ServiceRequest current = findForUpdate(account, id);
        if (Objects.equals(current.assigneeId(), staffId)) {
            return current;
        }
        if (original != null && !Objects.equals(current.assigneeId(), original.staffId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The assignment was changed in the meantime. Save again to replace it.");
        }
        SupportStaff selected = null;
        if (staffId != null) {
            // Lock the staff row so it cannot be deactivated or renamed while being assigned.
            selected = staffService.requireForUpdate(staffId);
            if (!selected.active()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot assign inactive staff");
            }
        }
        repository.updateAssignment(id, staffId);
        recordChange(account, id, HistoryField.ASSIGNEE, SupportStaff.historyLabel(current.assignee(), current.assigneeId()),
                selected == null ? null : SupportStaff.historyLabel(selected.name(), selected.id()));
        return findVisible(account, id);
    }

    public Page<RequestHistoryEntry> findHistory(UUID id, String cursor, int limit) {
        PageLimit.validate(limit);
        Long beforeId = parseCursor(cursor, "history");
        findById(id);
        return Page.of(history.findPage(id, beforeId, limit + 1), limit, last -> Long.toString(last.id()));
    }

    public Page<RequestComment> findComments(UUID id, String cursor, int limit) {
        PageLimit.validate(limit);
        Long beforeId = parseCursor(cursor, "comment");
        findById(id);
        return Page.of(repository.findComments(id, beforeId, limit + 1), limit, last -> Long.toString(last.id()));
    }

    @Transactional
    public RequestComment addComment(UUID id, String body) {
        Account account = currentAccount.required();
        // Locked, so a request the demo reset is deleting gives 404 instead of a foreign key error.
        ServiceRequest request = findForUpdate(account, id);
        RequestComment comment = repository.addComment(id, body.strip(), account.id(), account.username());
        emails.queueForOwner(id, account.id(), request.title(), "Support commented on your request \""
                + request.title() + "\":\n\n" + comment.body() + "\n\nRequest ID: " + id);
        return comment;
    }

    private static Long parseCursor(String cursor, String name) {
        if (cursor == null) return null;
        try {
            long parsed = Long.parseLong(cursor);
            if (parsed <= 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid " + name + " cursor");
        }
    }

    /** Requesters only see their own requests; support sees all of them. */
    private static UUID ownerScope(Account account) {
        return account.support() ? null : account.id();
    }

    private static ResponseStatusException notFound(UUID id) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Service request " + id + " was not found");
    }

    private ServiceRequest findVisible(Account account, UUID id) {
        return repository.findById(id, ownerScope(account))
                .orElseThrow(() -> notFound(id));
    }

    private ServiceRequest findForUpdate(Account account, UUID id) {
        return repository.findByIdForUpdate(id, ownerScope(account))
                .orElseThrow(() -> notFound(id));
    }

    private void recordChange(Account actor, UUID id, HistoryField field, String before, String after) {
        if (!Objects.equals(before, after)) {
            history.recordChange(id, field, before, after, actor.id(), actor.username());
        }
    }
}
