import { useState } from "react";

import type { Account, Role } from "./types";

export function AccountRow({
  account,
  own,
  disabled,
  changeRole,
  toggle,
  resetPassword,
  saveEmail,
}: {
  account: Account;
  own: boolean;
  disabled: boolean;
  changeRole: (role: Role) => Promise<boolean>;
  toggle: () => void;
  resetPassword: (password: string) => Promise<boolean>;
  saveEmail: (email: string) => Promise<boolean>;
}) {
  // Null until edited, so the boxes follow what the server last sent.
  const [roleChoice, setRoleChoice] = useState<Role | null>(null);
  const [password, setPassword] = useState("");
  const [emailDraft, setEmailDraft] = useState<string | null>(null);
  const role = roleChoice ?? account.role;
  const email = emailDraft ?? account.email ?? "";
  const emailUnchanged = email.trim() === (account.email ?? "");
  async function submitEmail() {
    if (disabled || emailUnchanged) return;
    if (await saveEmail(email.trim())) setEmailDraft(null);
  }
  return (
    <form
      className="record account-record"
      aria-label={`Account ${account.username}`}
      noValidate
      onSubmit={async (event) => {
        event.preventDefault();
        if (await resetPassword(password)) setPassword("");
      }}
    >
      <small>
        {[
          own ? `${account.username} (you)` : account.username,
          account.role === "SUPPORT" ? "Support" : "Requester",
          account.enabled ? "Active" : "Disabled",
          ...(account.locked ? ["Locked in the demo"] : []),
        ].join(" · ")}
      </small>
      {/* Only another support user can change your role or disable you, so nobody locks themselves out. */}
      {!own && !account.locked && (
        <>
          <select
            aria-label={`Role for ${account.username}`}
            value={role}
            disabled={disabled}
            onChange={(event) => setRoleChoice(event.target.value as Role)}
          >
            <option value="REQUESTER">Requester</option>
            <option value="SUPPORT">Support</option>
          </select>
          <button
            className="button button-secondary"
            type="button"
            aria-disabled={disabled || role === account.role}
            onClick={async () => {
              if (disabled || role === account.role) return;
              await changeRole(role);
              // A failed save goes back to the role the account really has.
              setRoleChoice(null);
            }}
          >
            Save role
          </button>
          <button
            className="button button-secondary"
            type="button"
            aria-disabled={disabled}
            onClick={toggle}
          >
            {account.enabled ? "Disable" : "Enable"}
          </button>
        </>
      )}
      {!account.locked && (
        <>
          <label className="form-field">
            <span>Email</span>
            <input
              type="email"
              aria-label={`Email for ${account.username}`}
              value={email}
              maxLength={254}
              autoComplete="off"
              readOnly={disabled}
              onChange={(event) => setEmailDraft(event.target.value)}
              onKeyDown={(event) => {
                // Enter would otherwise submit the form, which resets the password.
                if (event.key !== "Enter") return;
                event.preventDefault();
                void submitEmail();
              }}
            />
          </label>
          <button
            className="button button-secondary"
            type="button"
            aria-disabled={disabled || emailUnchanged}
            onClick={submitEmail}
          >
            Save email
          </button>
          <label className="form-field">
            <span>New password</span>
            <input
              type="password"
              aria-label={`New password for ${account.username}`}
              value={password}
              autoComplete="new-password"
              readOnly={disabled}
              onChange={(event) => setPassword(event.target.value)}
            />
          </label>
          <button className="button button-secondary" aria-disabled={disabled}>
            Reset password
          </button>
        </>
      )}
    </form>
  );
}
