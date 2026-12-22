import type { ServiceRequest } from "./types";
import { label } from "./helpers";

export function RequestSummary({
  request,
  support,
}: {
  request: ServiceRequest;
  support: boolean;
}) {
  return (
    <summary className="request-summary">
      <div className="request-heading-row">
        <h3 className="request-title" id={`request-title-${request.id}`}>
          {request.title}
        </h3>
        <div className="request-badges">
          {request.urgent && (
            <span className="pill urgency-urgent">Urgent</span>
          )}
          <span
            className={`pill status-${request.status.toLowerCase().replace("_", "-")}`}
          >
            {label(request.status)}
          </span>
          <span className={`pill priority-${request.priority.toLowerCase()}`}>
            {label(request.priority)}
          </span>
        </div>
      </div>
      <div className="request-meta">
        <span className="request-id">
          #{request.id.slice(0, 8).toUpperCase()}
        </span>
        <span>
          Created{" "}
          {new Date(request.createdAt).toLocaleDateString(undefined, {
            dateStyle: "medium",
          })}
        </span>
        {request.status === "NEW" &&
          !request.firstResponseAt &&
          request.respondBy && (
            <span>
              {new Date(request.respondBy) < new Date()
                ? "Response was due"
                : "Respond by"}{" "}
              {new Date(request.respondBy).toLocaleString(undefined, {
                dateStyle: "medium",
                timeStyle: "short",
              })}
            </span>
          )}
        {support && request.requester && (
          <span>Requested by {request.requester}</span>
        )}
        <span>
          Assigned staff: {request.assignee ?? "Unassigned"}
          {request.assigneeActive === false && " (inactive)"}
        </span>
      </div>
    </summary>
  );
}
