import { useState } from "react";

import { compareStaff } from "./helpers";
import type { Api, SupportStaff } from "./types";
import { ListPanel } from "./ListPanel";
import { usePagedList } from "./usePagedList";

interface Props {
  api: Api;
  onPage: (people: SupportStaff[]) => void;
  onSaved: (person: SupportStaff) => void;
}

const staffId = (person: SupportStaff) => person.id;
const normalize = (query: string) => query.trim();
const matches = (person: SupportStaff, search: string) =>
  person.name.toLowerCase().includes(search.toLowerCase());

export function StaffManagement({ api, onPage, onSaved }: Props) {
  const list = usePagedList<SupportStaff>(api, {
    path: "/api/staff",
    key: staffId,
    compare: compareStaff,
    normalize,
    matches,
    loadFailed: "Could not load staff",
    saveFailed: "Could not save staff",
    onPage,
  });
  const { items: people, disabled, setError, run, show } = list;
  const [name, setName] = useState("");

  function save(path: string, method: string, body: object, created = false) {
    return run(async () => {
      const person = await api<SupportStaff>(path, {
        method,
        body: JSON.stringify(body),
      });
      show(person);
      if (created) setName("");
      onSaved(person);
    }, "Staff saved.");
  }

  function valid(value: string) {
    if (!value.trim() || value.trim().length > 120) {
      setError("Enter a staff name between 1 and 120 characters.");
      return false;
    }
    return true;
  }

  return (
    <details id="staff-directory" className="directory">
      <summary>Manage support staff</summary>
      <p className="muted">
        People that requests can be assigned to. They do not have logins.
      </p>
      <form
        id="staff-create-form"
        noValidate
        onSubmit={(event) => {
          event.preventDefault();
          if (valid(name))
            void save("/api/staff", "POST", { name: name.trim() }, true);
        }}
      >
        <label className="form-field">
          <span>Staff name</span>
          <input
            value={name}
            maxLength={120}
            required
            readOnly={disabled}
            onChange={(event) => setName(event.target.value)}
          />
        </label>
        <button className="button button-secondary" aria-disabled={disabled}>
          Create staff
        </button>
      </form>
      <ListPanel
        list={list}
        name="staff"
        rowsLabel="Staff records"
        empty="No staff records yet."
      >
        {people.map((person) => (
          <StaffRow
            key={person.id}
            person={person}
            disabled={disabled}
            rename={async (value) =>
              valid(value) &&
              (await save(`/api/staff/${person.id}`, "PUT", {
                name: value.trim(),
              }))
            }
            toggle={() =>
              void save(`/api/staff/${person.id}/active`, "PATCH", {
                active: !person.active,
              })
            }
          />
        ))}
      </ListPanel>
    </details>
  );
}

function StaffRow({
  person,
  disabled,
  rename,
  toggle,
}: {
  person: SupportStaff;
  disabled: boolean;
  rename: (name: string) => Promise<boolean>;
  toggle: () => void;
}) {
  // Null until edited, so the box follows the saved name.
  const [draft, setDraft] = useState<string | null>(null);
  const name = draft ?? person.name;
  return (
    <form
      className="record staff-record"
      aria-label={`Staff ${person.name}`}
      noValidate
      onSubmit={async (event) => {
        event.preventDefault();
        if (await rename(name)) setDraft(null);
      }}
    >
      <small>{person.active ? "Active" : "Inactive"}</small>
      <input
        aria-label={`Name for ${person.name}`}
        value={name}
        required
        maxLength={120}
        readOnly={disabled}
        onChange={(event) => setDraft(event.target.value)}
      />
      <button className="button button-secondary" aria-disabled={disabled}>
        Save name
      </button>
      <button
        className="button button-secondary"
        type="button"
        aria-disabled={disabled}
        onClick={toggle}
      >
        {person.active ? "Deactivate" : "Reactivate"}
      </button>
    </form>
  );
}
