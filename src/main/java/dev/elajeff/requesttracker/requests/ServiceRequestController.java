package dev.elajeff.requesttracker.requests;

import java.net.URI;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import dev.elajeff.requesttracker.Page;
import dev.elajeff.requesttracker.history.RequestHistoryEntry;

@RestController
@RequestMapping("/api/requests")
public class ServiceRequestController {
    private final ServiceRequestService service;

    public ServiceRequestController(ServiceRequestService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<ServiceRequest> create(@Valid @RequestBody CreateServiceRequestRequest request) {
        ServiceRequest created = service.create(request.title(), request.description(), request.priority());
        return ResponseEntity.created(URI.create("/api/requests/" + created.id())).body(created);
    }

    @GetMapping
    public RequestQueuePage findAll(@RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) UUID staffId,
            @RequestParam(defaultValue = "false") boolean unassigned,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean urgent) {
        // Parsed by hand because Spring binds an empty enum parameter to null, and "status=" must be rejected.
        ServiceRequestStatus selectedStatus = null;
        if (status != null) {
            try {
                selectedStatus = ServiceRequestStatus.valueOf(status);
            } catch (IllegalArgumentException error) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid request status");
            }
        }
        return service.findPage(q, cursor, limit, staffId, unassigned, selectedStatus, urgent);
    }

    @GetMapping("/{id}")
    public ServiceRequest findById(@PathVariable UUID id) {
        return service.findById(id);
    }

    @PutMapping("/{id}")
    public ServiceRequest updateDetails(@PathVariable UUID id,
            @Valid @RequestBody UpdateServiceRequestDetailsRequest request) {
        return service.updateDetails(id, request.title(), request.description(), request.original());
    }

    @PatchMapping("/{id}/status")
    public ServiceRequest updateStatus(@PathVariable UUID id,
            @Valid @RequestBody UpdateServiceRequestStatusRequest request) {
        return service.updateStatus(id, request.status());
    }

    @PostMapping("/{id}/reopen")
    public ServiceRequest reopen(@PathVariable UUID id, @Valid @RequestBody ReopenServiceRequestRequest request) {
        return service.reopen(id, request.reason());
    }

    @PatchMapping("/{id}/priority")
    public ServiceRequest updatePriority(@PathVariable UUID id,
            @Valid @RequestBody UpdateServiceRequestPriorityRequest request) {
        return service.updatePriority(id, request.priority(), request.original());
    }

    @PatchMapping("/{id}/assignment")
    public ServiceRequest updateAssignment(@PathVariable UUID id,
            @Valid @RequestBody UpdateServiceRequestAssignmentRequest request) {
        return service.updateAssignment(id, request.staffId(), request.original());
    }

    @GetMapping("/{id}/history")
    public Page<RequestHistoryEntry> findHistory(@PathVariable UUID id,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "25") int limit) {
        return service.findHistory(id, cursor, limit);
    }

    @GetMapping("/{id}/comments")
    public Page<RequestComment> findComments(@PathVariable UUID id,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "25") int limit) {
        return service.findComments(id, cursor, limit);
    }

    @PostMapping("/{id}/comments")
    public ResponseEntity<RequestComment> addComment(@PathVariable UUID id,
            @Valid @RequestBody CreateRequestCommentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.addComment(id, request.body()));
    }
}
