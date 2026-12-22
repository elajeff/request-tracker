import type { SaveRequest, ServiceRequest } from "./types";
import { useDraft } from "./useDraft";

export function RequestDetailsForm({
  request,
  busy,
  save,
  notify,
  onClose,
}: {
  request: ServiceRequest;
  busy: boolean;
  save: (change: SaveRequest) => Promise<void>;
  notify: (message: string) => void;
  /** Gets the control that closed the form. */
  onClose: (control: HTMLElement) => void;
}) {
  const [draft, setDraft, discardDraft] = useDraft(`edit:${request.id}`, {
    title: request.title,
    description: request.description,
    // What the edit started from, so the server can refuse to overwrite a newer change.
    original: { title: request.title, description: request.description },
  });
  const { title, description, original } = draft;
  function close(control: HTMLElement) {
    discardDraft();
    onClose(control);
  }
  return (
    <form
      className="request-edit-form"
      onSubmit={(event) => {
        event.preventDefault();
        if (!title.trim() || !description.trim()) {
          notify("Enter both a title and a description.");
          return;
        }
        const form = event.currentTarget;
        void save({
          control: form,
          path: "",
          method: "PUT",
          body: {
            title: title.trim(),
            description: description.trim(),
            original,
          },
          fields: (item) => ({
            title: item.title,
            description: item.description,
          }),
          message: "Request details updated.",
          onSaved: () => close(form),
        });
      }}
    >
      <label className="form-field">
        <span>Title</span>
        <input
          autoFocus
          required
          maxLength={120}
          value={title}
          readOnly={busy}
          onChange={(event) =>
            setDraft({ ...draft, title: event.target.value })
          }
        />
      </label>
      <label className="form-field">
        <span>Description</span>
        <textarea
          required
          rows={3}
          maxLength={2000}
          value={description}
          readOnly={busy}
          onChange={(event) =>
            setDraft({ ...draft, description: event.target.value })
          }
        />
      </label>
      <div className="edit-actions">
        <button className="button button-primary" aria-disabled={busy}>
          Save changes
        </button>
        <button
          type="button"
          className="button button-secondary"
          disabled={busy}
          onClick={(event) => close(event.currentTarget)}
        >
          Cancel
        </button>
      </div>
    </form>
  );
}
