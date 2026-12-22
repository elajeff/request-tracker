import { useEffect, useEffectEvent, useRef } from "react";
import type { Api, RequestHistoryEntry, ServiceRequest } from "./types";
import { label } from "./helpers";
import { useRequestEntries } from "./useRequestEntries";

// Staff are stored as "name [ID]". The ID is left off the screen, except for a
// short code when a change is between two people with the same name.
const staffId = / \[([0-9a-f-]{36})\]$/;
const staffName = (value: string) => value.replace(staffId, "");

function changeText({ field, oldValue, newValue }: RequestHistoryEntry) {
  if (field === "CREATED") return `Created: ${newValue}`;
  if (field === "STAFF") {
    // A rename stores the new name the same way, so only it ends in an ID.
    const change = staffId.test(newValue!)
      ? `renamed to ${staffName(newValue!)}`
      : newValue!.toLowerCase();
    return `${staffName(oldValue!)} was ${change}`;
  }
  const sameName =
    oldValue && newValue && staffName(oldValue) === staffName(newValue);
  const shown = (value: string | null) => {
    if (value === null) return "Unassigned";
    if (field === "STATUS" || field === "PRIORITY") return label(value);
    if (field !== "ASSIGNEE") return value;
    return sameName
      ? value.replace(staffId, (_, id: string) => ` (${id.slice(0, 8)})`)
      : staffName(value);
  };
  return `${shown(oldValue)} → ${shown(newValue)}`;
}

export function History({
  request,
  api,
}: {
  request: ServiceRequest;
  api: Api;
}) {
  const history = useRequestEntries<RequestHistoryEntry>(
    api,
    request.id,
    "history",
  );
  const details = useRef<HTMLDetailsElement>(null);
  const reload = useEffectEvent(() => {
    if (details.current?.open) history.reload();
  });
  // These are the fields that write history entries. The escalation job sets urgent.
  useEffect(() => {
    reload();
  }, [
    request.title,
    request.description,
    request.status,
    request.priority,
    request.assigneeId,
    request.assignee,
    request.assigneeActive,
    request.urgent,
  ]);
  return (
    <details
      className="request-history"
      ref={details}
      onToggle={(event) => {
        if (event.currentTarget.open && !history.loaded) void history.load();
      }}
    >
      <summary>Change history</summary>
      <button
        className="button button-secondary"
        aria-disabled={history.busy}
        onClick={() => void history.load()}
      >
        Refresh history
      </button>
      <ol
        className="history-list"
        aria-label={`Change history for ${request.title}`}
      >
        {history.entries.map((entry) => (
          <li className="history-entry" key={entry.id}>
            <strong>
              {new Date(entry.changedAt).toLocaleString()} ·{" "}
              {entry.field.toLowerCase()} ·{" "}
              {entry.actorUsername ?? "Actor not recorded"}
            </strong>
            <p>{changeText(entry)}</p>
          </li>
        ))}
      </ol>
      <p role="status">
        {history.busy
          ? "Loading history…"
          : history.error ||
            (history.loaded && !history.entries.length
              ? "No recorded changes."
              : "")}
      </p>
      {history.hasMore && (
        <button
          className="button button-secondary"
          aria-disabled={history.busy}
          onClick={() => void history.load(true)}
        >
          Load older changes
        </button>
      )}
    </details>
  );
}
