import type { SaveRequest, ServiceRequest } from "./types";
import { useDraft } from "./useDraft";

export function ReopenForm({
  request,
  busy,
  save,
}: {
  request: ServiceRequest;
  busy: boolean;
  save: (change: SaveRequest) => Promise<void>;
}) {
  const [reason, setReason, discardReason] = useDraft(
    `reopen:${request.id}`,
    "",
  );
  const reopen = (control: HTMLElement, body: { reason?: string }) =>
    void save({
      control,
      path: "/reopen",
      method: "POST",
      body,
      fields: (item) => ({
        status: item.status,
        respondBy: item.respondBy,
        firstResponseAt: item.firstResponseAt,
        urgent: item.urgent,
      }),
      message: "Request reopened.",
      onSaved: discardReason,
    });
  return (
    <details className="request-reopen">
      <summary>Reopen request</summary>
      <form
        onSubmit={(event) => {
          event.preventDefault();
          reopen(event.currentTarget, { reason });
        }}
      >
        <label className="form-field">
          <span>Why does it need reopening?</span>
          <textarea
            maxLength={2000}
            rows={3}
            value={reason}
            readOnly={busy}
            onChange={(event) => setReason(event.target.value)}
          />
          <small className="field-hint">Added as a comment</small>
        </label>
        <div className="edit-actions">
          <button
            className="button button-primary"
            disabled={!reason.trim()}
            aria-disabled={busy}
          >
            Reopen with this reason
          </button>
          <button
            type="button"
            className="button button-secondary"
            aria-disabled={busy}
            onClick={(event) => reopen(event.currentTarget, {})}
          >
            Reopen, no reason provided
          </button>
        </div>
      </form>
    </details>
  );
}
