import { useRef, useState } from "react";
import type { SaveRequest, ServiceRequest, SupportStaff } from "./types";
import { compareStaff, staffLabel } from "./helpers";

export function AssignmentForm({
  request,
  staff,
  busy,
  save,
}: {
  request: ServiceRequest;
  staff: SupportStaff[];
  busy: boolean;
  save: (change: SaveRequest) => Promise<void>;
}) {
  const [assignment, setAssignment] = useState<string | null>(null);
  const select = useRef<HTMLSelectElement>(null);
  // Drop a pending choice if that person was deactivated before it was saved.
  const pending =
    assignment !== null &&
    assignment !== request.assigneeId &&
    staff.some((person) => person.id === assignment && !person.active)
      ? null
      : assignment;
  const choices = staff.filter(
    (person) =>
      person.active ||
      person.id === request.assigneeId ||
      person.id === pending,
  );
  if (
    request.assigneeId &&
    !choices.some((person) => person.id === request.assigneeId)
  )
    choices.push({
      id: request.assigneeId,
      name: request.assignee ?? "",
      active: request.assigneeActive === true,
    });
  return (
    <form
      className="assignment-form"
      onSubmit={(event) => {
        event.preventDefault();
        void save({
          control: select.current,
          path: "/assignment",
          method: "PATCH",
          body: pending ? { staffId: pending } : { unassign: true },
          fields: (item) => ({
            assignee: item.assignee,
            assigneeId: item.assigneeId,
            assigneeActive: item.assigneeActive,
          }),
          message: "Assignment updated.",
          onSaved: () => setAssignment(null),
        });
      }}
    >
      <label className="form-field">
        <span>Assigned support staff</span>
        <select
          ref={select}
          className="control-select assignment-select"
          aria-label={`Assigned staff for ${request.title}`}
          value={pending ?? request.assigneeId ?? ""}
          disabled={busy}
          onChange={(event) => setAssignment(event.target.value)}
        >
          <option value="">Unassigned</option>
          {choices.sort(compareStaff).map((person) => (
            <option key={person.id} value={person.id} disabled={!person.active}>
              {staffLabel(person, choices)}
            </option>
          ))}
        </select>
      </label>
      <button
        className="button button-secondary"
        disabled={pending === null || pending === (request.assigneeId ?? "")}
        aria-disabled={busy}
      >
        Save assignment
      </button>
      <small>More staff are listed under Manage support staff.</small>
    </form>
  );
}
