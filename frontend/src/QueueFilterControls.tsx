import type { SupportStaff } from "./types";
import type { QueueFilters } from "./useRequestQueue";
import { compareStaff, label, requestStatuses, staffLabel } from "./helpers";

export function QueueFilterControls({
  filters,
  onChange,
  support,
  staff,
}: {
  filters: QueueFilters;
  onChange: (filters: QueueFilters) => void;
  support: boolean;
  staff: SupportStaff[];
}) {
  return (
    <>
      <label className="search-field">
        <span className="visually-hidden">Search requests</span>
        <span className="search-symbol" aria-hidden="true">
          ⌕
        </span>
        <input
          type="search"
          value={filters.query}
          onChange={(event) =>
            onChange({ ...filters, query: event.target.value })
          }
        />
      </label>
      <label className="control-field">
        <span>Status</span>
        <select
          className="control-select"
          aria-label="Filter by status"
          value={filters.status}
          onChange={(event) =>
            onChange({ ...filters, status: event.target.value })
          }
        >
          <option value="">All statuses</option>
          {requestStatuses.map((value) => (
            <option key={value} value={value}>
              {label(value)}
            </option>
          ))}
        </select>
      </label>
      {support && (
        <label className="control-field">
          <span>Assigned staff</span>
          <select
            className="control-select"
            aria-label="Filter by assigned staff"
            value={filters.staff}
            onChange={(event) =>
              onChange({ ...filters, staff: event.target.value })
            }
          >
            <option value="">All staff</option>
            <option value="unassigned">Unassigned</option>
            {[...staff].sort(compareStaff).map((person) => (
              <option key={person.id} value={person.id}>
                {staffLabel(person, staff)}
              </option>
            ))}
          </select>
        </label>
      )}
      {support && (
        <label className="control-field">
          <span>Urgency</span>
          <select
            className="control-select"
            aria-label="Filter by urgency"
            value={filters.urgency}
            onChange={(event) =>
              onChange({ ...filters, urgency: event.target.value })
            }
          >
            <option value="">All requests</option>
            <option value="urgent">Urgent only</option>
          </select>
        </label>
      )}
    </>
  );
}
