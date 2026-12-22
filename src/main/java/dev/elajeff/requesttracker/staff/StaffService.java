package dev.elajeff.requesttracker.staff;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import dev.elajeff.requesttracker.Page;
import dev.elajeff.requesttracker.PageLimit;
import dev.elajeff.requesttracker.requests.ServiceRequestRepository;
import dev.elajeff.requesttracker.security.Account;
import dev.elajeff.requesttracker.security.CurrentAccount;

@Service
public class StaffService {
    private final StaffRepository repository;
    private final ServiceRequestRepository requests;
    private final CurrentAccount currentAccount;

    public StaffService(StaffRepository repository, ServiceRequestRepository requests, CurrentAccount currentAccount) {
        this.repository = repository;
        this.requests = requests;
        this.currentAccount = currentAccount;
    }

    public SupportStaff create(String name) {
        return repository.create(name.strip());
    }

    public Page<SupportStaff> findPage(String cursor, int limit, String query) {
        PageLimit.validate(limit);
        StaffCursor after = cursor == null ? null : StaffCursor.decode(cursor);
        List<SupportStaff> rows = repository.findPage(after, limit + 1, query.strip());
        List<SupportStaff> items = List.copyOf(rows.subList(0, Math.min(limit, rows.size())));
        return new Page<>(items, rows.size() > limit ? StaffCursor.after(items.getLast()).encode() : null);
    }

    @Transactional
    public SupportStaff rename(UUID id, String name) {
        requireForUpdate(id);
        return repository.rename(id, name.strip());
    }

    @Transactional
    public SupportStaff setActive(UUID id, boolean active) {
        SupportStaff current = requireForUpdate(id);
        if (active && current.name().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Rename blank legacy staff before activation");
        }
        if (current.active() != active) {
            Account account = currentAccount.required();
            requests.recordStaffChange(id, SupportStaff.historyLabel(current.name(), id),
                    active ? "REACTIVATED" : "DEACTIVATED", account.id(), account.username());
        }
        return repository.setActive(id, active);
    }

    public SupportStaff requireForUpdate(UUID id) {
        return repository.findByIdForUpdate(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff record not found"));
    }
}
