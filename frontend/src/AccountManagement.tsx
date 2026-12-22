import { useState } from "react";

import type { Account, Api, Role } from "./types";
import { AccountRow } from "./AccountRow";
import { ListPanel } from "./ListPanel";
import { usePagedList } from "./usePagedList";

const USERNAME_PATTERN = /^[a-z0-9][a-z0-9._-]{2,63}$/;

interface Props {
  api: Api;
  username: string;
  // Resetting your own password ends your session on the server.
  onOwnSessionEnded: () => void;
}

const accountUsername = (account: Account) => account.username;
const normalize = (query: string) => query.trim().toLowerCase();
const matches = (account: Account, search: string) =>
  account.username.includes(search);

function passwordProblem(password: string) {
  return password.length < 12 || new TextEncoder().encode(password).length > 72
    ? "Passwords need at least 12 characters and at most 72 bytes."
    : "";
}

export function AccountManagement({ api, username, onOwnSessionEnded }: Props) {
  const list = usePagedList<Account>(api, {
    path: "/api/accounts",
    key: accountUsername,
    normalize,
    matches,
    loadFailed: "Could not load accounts",
    saveFailed: "Could not save account",
  });
  const { items: accounts, disabled, setError, run, show } = list;
  const [newUsername, setNewUsername] = useState("");
  const [newPassword, setNewPassword] = useState("");
  const [newRole, setNewRole] = useState<Role>("REQUESTER");
  const [newEmail, setNewEmail] = useState("");

  // For the changes the server answers with the updated account.
  function save(
    path: string,
    method: string,
    body: object,
    success: string,
    created = false,
  ) {
    return run(async () => {
      show(await api<Account>(path, { method, body: JSON.stringify(body) }));
      if (created) {
        setNewUsername("");
        setNewPassword("");
        setNewEmail("");
      }
    }, success);
  }

  function create() {
    if (!USERNAME_PATTERN.test(newUsername)) {
      setError(
        "Usernames are 3-64 lowercase letters, digits, dots, underscores or hyphens.",
      );
      return;
    }
    const problem = passwordProblem(newPassword);
    if (problem) {
      setError(problem);
      return;
    }
    void save(
      "/api/accounts",
      "POST",
      {
        username: newUsername,
        role: newRole,
        password: newPassword,
        // Left out when empty: backends without account emails reject the field.
        email: newEmail.trim() || undefined,
      },
      "Account created.",
      true,
    );
  }

  async function resetPassword(account: Account, password: string) {
    const problem = passwordProblem(password);
    if (problem) {
      setError(problem);
      return false;
    }
    const own = account.username === username;
    const saved = await run(
      () =>
        api<void>(`/api/accounts/${account.username}/password`, {
          method: "PUT",
          body: JSON.stringify({ password }),
        }),
      "Password reset.",
    );
    if (saved && own) onOwnSessionEnded();
    return saved;
  }

  return (
    <details className="directory">
      <summary>Manage accounts</summary>
      <p className="muted">
        Login accounts. Disabling an account, changing its role or resetting its
        password signs it out.
      </p>
      <form
        id="account-create-form"
        noValidate
        onSubmit={(event) => {
          event.preventDefault();
          create();
        }}
      >
        <label className="form-field">
          <span>Username</span>
          <input
            value={newUsername}
            maxLength={64}
            autoComplete="off"
            required
            readOnly={disabled}
            onChange={(event) => setNewUsername(event.target.value)}
          />
        </label>
        <label className="form-field">
          <span>Initial password</span>
          <input
            type="password"
            value={newPassword}
            autoComplete="new-password"
            required
            readOnly={disabled}
            onChange={(event) => setNewPassword(event.target.value)}
          />
        </label>
        <label className="form-field">
          <span>Role</span>
          <select
            value={newRole}
            disabled={disabled}
            onChange={(event) => setNewRole(event.target.value as Role)}
          >
            <option value="REQUESTER">Requester</option>
            <option value="SUPPORT">Support</option>
          </select>
        </label>
        <label className="form-field">
          <span>Email (optional)</span>
          <input
            type="email"
            value={newEmail}
            maxLength={254}
            autoComplete="off"
            readOnly={disabled}
            onChange={(event) => setNewEmail(event.target.value)}
          />
        </label>
        <button className="button button-secondary" aria-disabled={disabled}>
          Create account
        </button>
      </form>
      <ListPanel
        list={list}
        name="accounts"
        savingName="account"
        rowsLabel="Accounts"
      >
        {accounts.map((account) => (
          <AccountRow
            key={account.username}
            account={account}
            own={account.username === username}
            disabled={disabled}
            changeRole={(role) =>
              save(
                `/api/accounts/${account.username}/role`,
                "PATCH",
                { role },
                "Role changed.",
              )
            }
            toggle={() =>
              void save(
                `/api/accounts/${account.username}/enabled`,
                "PATCH",
                { enabled: !account.enabled },
                account.enabled ? "Account disabled." : "Account enabled.",
              )
            }
            resetPassword={(password) => resetPassword(account, password)}
            saveEmail={(email) =>
              save(
                `/api/accounts/${account.username}/email`,
                "PUT",
                { email },
                "Email saved.",
              )
            }
          />
        ))}
      </ListPanel>
    </details>
  );
}
