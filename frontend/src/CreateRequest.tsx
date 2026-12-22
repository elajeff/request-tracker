import { useRef, useState } from "react";
import { errorMessage, label, requestPriorities } from "./helpers";
import type { Api, ServiceRequest } from "./types";
import { useDraft } from "./useDraft";

export function CreateRequest({
  api,
  support,
  onCreated,
}: {
  api: Api;
  support: boolean;
  onCreated: (item: ServiceRequest) => void;
}) {
  const [draft, setDraft, discardDraft] = useDraft("create", {
    title: "",
    description: "",
    priority: "MEDIUM",
  });
  const { title, description, priority } = draft;
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  // Only phones use this; wider screens always show the form.
  const [open, setOpen] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  return (
    <>
      <button
        type="button"
        className={`button button-full new-request ${open ? "button-secondary" : "button-primary"}`}
        aria-expanded={open}
        aria-controls="create-form"
        aria-disabled={busy}
        onClick={() => !busy && setOpen(!open)}
      >
        {open ? "Close form" : "New request"}
      </button>
      <form
        id="create-form"
        className={open ? "open" : undefined}
        onSubmit={async (event) => {
          event.preventDefault();
          if (busy) return;
          if (!title.trim() || !description.trim()) {
            setNotice("Enter both a title and a description.");
            return;
          }
          setBusy(true);
          setNotice("");
          try {
            const created = await api<ServiceRequest>("/api/requests", {
              method: "POST",
              body: JSON.stringify({
                title: title.trim(),
                description: description.trim(),
                priority: support ? priority : "MEDIUM",
              }),
            });
            onCreated(created);
            discardDraft();
            setNotice("Request created successfully.");
            input.current?.focus();
          } catch (error) {
            setNotice(`Could not create request: ${errorMessage(error)}`);
          } finally {
            setBusy(false);
          }
        }}
      >
        <label className="form-field">
          <span>
            Title <span className="required">*</span>
          </span>
          <input
            ref={input}
            required
            maxLength={120}
            value={title}
            readOnly={busy}
            onChange={(event) =>
              setDraft({ ...draft, title: event.target.value })
            }
          />
          <small className="field-hint">{title.length} / 120</small>
        </label>
        <label className="form-field">
          <span>
            Description <span className="required">*</span>
          </span>
          <textarea
            required
            maxLength={2000}
            rows={4}
            value={description}
            readOnly={busy}
            onChange={(event) =>
              setDraft({ ...draft, description: event.target.value })
            }
          />
          <small className="field-hint">{description.length} / 2000</small>
        </label>
        {support && (
          <label className="form-field">
            <span>Priority</span>
            <select
              value={priority}
              disabled={busy}
              onChange={(event) =>
                setDraft({ ...draft, priority: event.target.value })
              }
            >
              {requestPriorities.map((value) => (
                <option key={value} value={value}>
                  {label(value)}
                </option>
              ))}
            </select>
          </label>
        )}
        {notice && (
          <p id="create-notice" className="notice" role="status">
            {notice}
          </p>
        )}
        <button
          className="button button-primary button-full"
          aria-disabled={busy}
        >
          {busy ? "Creating…" : "Create request"}
        </button>
      </form>
    </>
  );
}
