import { useRef, useState } from "react";
import type { SaveRequest, ServiceRequest } from "./types";
import { Options } from "./Options";

/** The status or priority select, with a Save button once another value is picked. */
export function SaveSelect({
  field,
  name,
  request,
  options,
  original,
  fields,
  busy,
  save,
}: {
  field: "status" | "priority";
  name: string;
  request: ServiceRequest;
  options: string[];
  /** What the card shows, so the server can refuse to overwrite a newer change. */
  original?: Partial<ServiceRequest>;
  fields: SaveRequest["fields"];
  busy: boolean;
  save: (change: SaveRequest) => Promise<void>;
}) {
  const [choice, setChoice] = useState<string | null>(null);
  const select = useRef<HTMLSelectElement>(null);
  // Arrow keys on a closed select fire change on Windows, and status only
  // moves forward, so the choice is saved with a button. A choice left over
  // from an older status is no longer offered and is ignored.
  const pending =
    choice !== null && choice !== request[field] && options.includes(choice)
      ? choice
      : null;
  return (
    <div className="control-group">
      <label className="control-field">
        <span>{name}</span>
        <select
          ref={select}
          className="control-select"
          aria-label={`${name} for ${request.title}`}
          value={pending ?? request[field]}
          disabled={busy || options.length === 1}
          onChange={(event) => setChoice(event.target.value)}
        >
          <Options values={options} />
        </select>
      </label>
      {pending && (
        <button
          className="button button-secondary control-save"
          aria-label={`Save ${field} for ${request.title}`}
          aria-disabled={busy}
          onClick={() =>
            void save({
              control: select.current,
              path: `/${field}`,
              method: "PATCH",
              body: { [field]: pending, original },
              fields,
              message: `${name} updated.`,
              onSaved: () => setChoice(null),
            })
          }
        >
          Save {field}
        </button>
      )}
    </div>
  );
}
