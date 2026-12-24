import { memo, useEffect, useRef, useState } from "react";
import type { Api, SaveRequest, ServiceRequest, SupportStaff } from "./types";
import { errorMessage, requestPriorities } from "./helpers";
import { AssignmentForm } from "./AssignmentForm";
import { Comments } from "./Comments";
import { History } from "./History";
import { ReopenForm } from "./ReopenForm";
import { RequestDetailsForm } from "./RequestDetailsForm";
import { RequestSummary } from "./RequestSummary";
import { SaveSelect } from "./SaveSelect";

const nextStatuses = {
  NEW: ["NEW", "IN_PROGRESS"],
  IN_PROGRESS: ["IN_PROGRESS", "RESOLVED"],
  RESOLVED: ["RESOLVED"],
};

// Memoised, so typing in the search box doesn't redraw every card.
export const RequestCard = memo(function RequestCard({
  request,
  api,
  support,
  staff,
  onUpdated,
}: {
  request: ServiceRequest;
  api: Api;
  support: boolean;
  staff: SupportStaff[];
  onUpdated: (request: ServiceRequest, fields: Partial<ServiceRequest>) => void;
}) {
  const [open, setOpen] = useState(false);
  const [editing, setEditing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  const lock = useRef(false);
  const card = useRef<HTMLElement>(null);
  const editButton = useRef<HTMLButtonElement>(null);
  const lastControl = useRef<HTMLElement | null>(null);
  // A finished save or Cancel can remove or disable the button that had focus.
  // Then focus goes to the control it belonged to, or if that is gone or
  // disabled too, to Edit details or the card.
  useEffect(() => {
    if (busy || !lastControl.current) return;
    const control = lastControl.current;
    lastControl.current = null;
    const active = document.activeElement;
    if (active && active !== document.body && !active.matches(":disabled"))
      return;
    for (const next of [control, editButton.current, card.current]) {
      next?.focus();
      if (next && document.activeElement === next) return;
    }
  }, [busy, editing]);
  async function save({
    control,
    path,
    method,
    body,
    fields,
    message,
    onSaved,
  }: SaveRequest) {
    if (lock.current) return;
    lock.current = true;
    lastControl.current = control;
    setBusy(true);
    setNotice("");
    try {
      const updated = await api<ServiceRequest>(
        `/api/requests/${request.id}${path}`,
        { method, body: JSON.stringify(body) },
      );
      onUpdated(request, fields(updated));
      onSaved();
      setNotice(message);
    } catch (error) {
      setNotice(`Could not update request: ${errorMessage(error)}`);
      // Refused because the request changed, so show what it is now.
      if (error instanceof Error && error.cause === 409)
        await api<ServiceRequest>(`/api/requests/${request.id}`).then(
          (latest) => onUpdated(request, latest),
          () => {},
        );
    } finally {
      lock.current = false;
      setBusy(false);
    }
  }
  return (
    <article
      ref={card}
      tabIndex={-1}
      className="request-card"
      data-request-id={request.id}
      aria-labelledby={`request-title-${request.id}`}
    >
      {notice && (
        <p className="notice" role="status">
          {notice}
        </p>
      )}
      <details onToggle={(event) => setOpen(event.currentTarget.open)}>
        <RequestSummary request={request} support={support} />
        <div className="request-body">
          <p className="request-description">{request.description}</p>
          {!editing && (support || request.status === "NEW") && (
            <button
              ref={editButton}
              className="button button-secondary request-edit-button"
              aria-label={`Edit details for ${request.title}`}
              onClick={() => setEditing(true)}
            >
              Edit details
            </button>
          )}
          {editing && (
            <RequestDetailsForm
              request={request}
              busy={busy}
              save={save}
              notify={setNotice}
              onClose={(control) => {
                lastControl.current = control;
                setEditing(false);
              }}
            />
          )}
          {request.status === "RESOLVED" && (
            <ReopenForm request={request} busy={busy} save={save} />
          )}
          {support && (
            <>
              <div className="request-controls">
                <SaveSelect
                  field="status"
                  name="Status"
                  request={request}
                  options={nextStatuses[request.status]}
                  fields={(item) => ({
                    status: item.status,
                    urgent: item.urgent,
                  })}
                  busy={busy}
                  save={save}
                />
                <SaveSelect
                  field="priority"
                  name="Priority"
                  request={request}
                  options={requestPriorities}
                  original={{ priority: request.priority }}
                  fields={(item) => ({
                    priority: item.priority,
                    respondBy: item.respondBy,
                    urgent: item.urgent,
                  })}
                  busy={busy}
                  save={save}
                />
              </div>
              <AssignmentForm
                request={request}
                staff={staff}
                busy={busy}
                save={save}
              />
            </>
          )}
          <History request={request} api={api} cardOpen={open} />
          <Comments
            request={request}
            api={api}
            cardOpen={open}
            onPosted={(comment) => {
              // The first support comment is the response, which also clears urgent.
              if (support && !request.firstResponseAt)
                onUpdated(request, {
                  firstResponseAt: comment.createdAt,
                  urgent: false,
                });
            }}
          />
        </div>
      </details>
    </article>
  );
});
