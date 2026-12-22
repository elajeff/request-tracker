package dev.elajeff.requesttracker.security;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import dev.elajeff.requesttracker.Page;
import dev.elajeff.requesttracker.PageLimit;
import dev.elajeff.requesttracker.requests.ServiceRequestRepository;

// Shared by the admin API and the command line, so both apply the same rules. Also sets up the demo accounts at startup.
@Service
public class AccountAdministration {
    // The request history names the escalation job this way, so no account may take it.
    public static final String SYSTEM_USERNAME = "system";
    // Public on purpose: the sign-in page offers these accounts and their password to every visitor.
    private static final Map<String, AccountRole> DEMO_ACCOUNTS =
            Map.of("demo-requester", AccountRole.REQUESTER, "demo-support", AccountRole.SUPPORT);

    private final PasswordEncoder passwords;
    private final AccountRepository accounts;
    private final ServiceRequestRepository requests;
    private final String demoPassword;
    private final String demoOwner;

    public AccountAdministration(PasswordEncoder passwords, AccountRepository accounts, ServiceRequestRepository requests,
            @Value("${demo.password:}") String demoPassword, @Value("${demo.owner:}") String demoOwner) {
        this.passwords = passwords;
        this.accounts = accounts;
        this.requests = requests;
        this.demoPassword = demoPassword;
        this.demoOwner = demoOwner;
    }

    // Runs on every start and demo reset, and puts back the password, enabled flag and role of existing demo rows.
    @EventListener(ApplicationReadyEvent.class)
    public void saveDemoAccounts() {
        if (demoPassword.isEmpty()) return;
        validatePassword(demoPassword);
        DEMO_ACCOUNTS.forEach((username, role) -> {
            String hash = passwords.encode(demoPassword);
            if (accounts.insert(UUID.randomUUID(), username, hash, role, null).isEmpty()) {
                accounts.setPasswordHash(username, hash);
                accounts.setEnabled(username, true);
                accounts.setRole(username, role);
            }
        });
    }

    public Page<AccountListItem> findPage(String cursor, int limit, String query) {
        PageLimit.validate(limit);
        if (cursor != null && !validUsername(cursor)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid account cursor");
        }
        List<Account> rows = accounts.findPage(cursor, limit + 1, query.strip(),
                demoPassword.isEmpty() ? null : demoOwner);
        List<AccountListItem> items = rows.subList(0, Math.min(limit, rows.size())).stream()
                .map(account -> new AccountListItem(account, isProtected(account.username()))).toList();
        return new Page<>(items, rows.size() > limit ? items.getLast().account().username() : null);
    }

    @Transactional
    public Account create(String username, String role, String password) {
        return create(username, role, password, null);
    }

    @Transactional
    public Account create(String username, String role, String password, String email) {
        validateUsername(username);
        if (username.equals(SYSTEM_USERNAME)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The username system is reserved");
        }
        AccountRole accountRole = parseRole(role);
        validatePassword(password);
        String address = parseEmail(email);
        return accounts.insert(UUID.randomUUID(), username, passwords.encode(password), accountRole, address)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Account already exists"));
    }

    @Transactional
    public Account setEmail(String username, String email) {
        validateUsername(username);
        keepProtectedAccount(username);
        return found(accounts.setEmail(username, parseEmail(email)));
    }

    @Transactional
    public Account setEnabled(String username, boolean enabled) {
        validateUsername(username);
        keepProtectedAccount(username);
        if (!enabled) keepOneSupport(username);
        Account account = found(accounts.setEnabled(username, enabled));
        if (!enabled) accounts.deleteSessions(username);
        return account;
    }

    @Transactional
    public Account changeRole(String username, String role) {
        validateUsername(username);
        keepProtectedAccount(username);
        AccountRole newRole = parseRole(role);
        Account current = found(accounts.find(username));
        if (current.role() == newRole) return current;
        if (newRole == AccountRole.REQUESTER) keepOneSupport(username);
        Account account = found(accounts.setRole(username, newRole));
        // A session keeps the role it logged in with, so it has to end.
        accounts.deleteSessions(username);
        return account;
    }

    @Transactional
    public void resetPassword(String username, String password) {
        validateUsername(username);
        keepProtectedAccount(username);
        validatePassword(password);
        found(accounts.setPasswordHash(username, passwords.encode(password)));
        accounts.deleteSessions(username);
    }

    @Transactional
    public void claimLegacy(String username, UUID requestId) {
        validateUsername(username);
        UUID ownerId = accounts.lockActiveRequesterId(username).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.BAD_REQUEST, "Active requester account required"));
        if (!requests.setOwnerIfNone(requestId, ownerId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ownerless request not found; existing ownership cannot be replaced");
        }
        // The local operator is not the target account; leave the actor unattributed.
        requests.recordChange(requestId, "OWNER", null, username + " [" + ownerId + "]", null, null);
    }

    // Lock every enabled SUPPORT row first, so two people removing each other at the same time cannot both succeed.
    private void keepOneSupport(String username) {
        var support = accounts.lockEnabledSupportUsernames();
        if (support.equals(List.of(username))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "At least one active SUPPORT account is required");
        }
    }

    // Anyone can sign in as demo-support, so demo mode also locks the account named by demo.owner.
    private void keepProtectedAccount(String username) {
        if (isProtected(username)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Demo and owner accounts cannot be changed");
        }
    }

    private boolean isProtected(String username) {
        return !demoPassword.isEmpty() && (DEMO_ACCOUNTS.containsKey(username) || username.equals(demoOwner));
    }

    private static Account found(Optional<Account> account) {
        return account.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
    }

    private static void validateUsername(String username) {
        if (!validUsername(username)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Username must be 3-64 lowercase letters, digits, dots, underscores or hyphens");
        }
    }

    private static boolean validUsername(String username) {
        return username != null && username.matches("[a-z0-9][a-z0-9._-]{2,63}");
    }

    private static AccountRole parseRole(String role) {
        return Stream.of(AccountRole.values()).filter(candidate -> candidate.name().equals(role)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Role must be REQUESTER or SUPPORT"));
    }

    // Null when there is no address. Commas and angle brackets could make one value name several recipients.
    private static String parseEmail(String email) {
        if (email == null || email.isBlank()) return null;
        String address = email.strip();
        if (address.length() > 254 || !address.matches("[^@\\s\\p{Cntrl},;:<>\"()\\[\\]]+@[^@\\s\\p{Cntrl},;:<>\"()\\[\\]]+")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter one email address, like name@example.com");
        }
        return address;
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Password must contain at least 12 characters and at most 72 UTF-8 bytes");
        }
    }
}
