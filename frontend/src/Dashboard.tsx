import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { Api, Page, SupportStaff } from "./types";
import {
  anyFilterSet,
  useRequestQueue,
  type QueueFilters,
} from "./useRequestQueue";
import { useAutoRefresh } from "./useAutoRefresh";
import { QueueFilterControls } from "./QueueFilterControls";
import { RequestStats } from "./RequestStats";
import { StaffManagement } from "./StaffManagement";
import { AccountManagement } from "./AccountManagement";
import { RequestCard } from "./RequestCard";
import { errorMessage, uniqueById } from "./helpers";
import { CreateRequest } from "./CreateRequest";

export function Dashboard({
  api,
  support,
  username,
  logout,
  onSessionEnded,
  onConnection,
}: {
  api: Api;
  support: boolean;
  username: string;
  logout: () => Promise<void>;
  onSessionEnded: () => void;
  onConnection: (connected: boolean) => void;
}) {
  const [filters, setFilters] = useState<QueueFilters>({
    query: "",
    staff: "",
    status: "",
    urgency: "",
  });
  const [directory, setDirectory] = useState<SupportStaff[]>([]);
  const [notice, setNotice] = useState("");
  const queue = useRequestQueue(api, filters, onConnection);
  const list = useRef<HTMLDivElement>(null);
  // The list stays as it is while a card is open, so nothing moves or
  // disappears while someone reads or types in it.
  const noCardOpen = () =>
    !list.current?.querySelector(".request-card > details[open]");
  // Bumped to load the staff again.
  const [staffLoads, setStaffLoads] = useState(0);
  const reloadStaff = () => setStaffLoads((previous) => previous + 1);
  const refresh = () => {
    queue.refresh();
    reloadStaff();
  };
  useAutoRefresh(() => {
    if (!noCardOpen() || !queue.refreshInBackground(noCardOpen)) return false;
    reloadStaff();
    return true;
  });
  // Directory records are fresher; assignees fill in people not loaded yet.
  const knownStaff = useMemo(
    () => uniqueById([...queue.assignees, ...directory]),
    [queue.assignees, directory],
  );
  const receiveStaff = useCallback(
    (people: SupportStaff[]) =>
      setDirectory((previous) => uniqueById([...previous, ...people])),
    [],
  );
  // The staff panel loads a page at a time, but assigning and filtering need everyone.
  useEffect(() => {
    if (!support) return;
    const controller = new AbortController();
    const loadEveryone = async () => {
      let cursor: string | null = null;
      do {
        const params = new URLSearchParams({ limit: "100" });
        if (cursor) params.set("cursor", cursor);
        const page: Page<SupportStaff> = await api(`/api/staff?${params}`, {
          signal: controller.signal,
        });
        receiveStaff(page.items);
        cursor = page.nextCursor;
      } while (cursor);
    };
    loadEveryone().then(
      () => setNotice(""),
      (error) => {
        if (!controller.signal.aborted)
          setNotice(
            `Could not load the staff to assign: ${errorMessage(error)}`,
          );
      },
    );
    return () => controller.abort();
  }, [api, support, receiveStaff, staffLoads]);
  const filtered = anyFilterSet(filters);
  return (
    <main className="page">
      <header className="page-heading">
        <h1>Service requests</h1>
        <div className="page-actions">
          <p className="signed-in">
            Signed in as <strong>{username}</strong>{" "}
            <span className="role-badge">
              {support ? "Support" : "Requester"}
            </span>
          </p>
          <button className="button button-secondary" onClick={refresh}>
            Refresh
          </button>
          <button
            className="button button-secondary"
            onClick={() =>
              void logout().catch((error) =>
                setNotice(`Could not sign out: ${errorMessage(error)}`),
              )
            }
          >
            Sign out
          </button>
        </div>
      </header>
      <RequestStats counts={queue.counts} />
      <div className="workspace">
        <section className="panel queue-panel" aria-labelledby="queue-heading">
          <div className="panel-header">
            <div>
              <h2 id="queue-heading">Request queue</h2>
              <p className="muted">
                {filtered
                  ? `${queue.requests.length} matching requests loaded`
                  : `Showing ${queue.requests.length} of ${queue.counts.total} requests`}
              </p>
            </div>
            <QueueFilterControls
              filters={filters}
              onChange={setFilters}
              support={support}
              staff={knownStaff}
            />
          </div>
          <div className="queue-messages">
            {queue.error && (
              <div className="notice" role="status">
                {queue.error}
              </div>
            )}
            {notice && (
              <div className="notice" role="status">
                {notice}
              </div>
            )}
          </div>
          {queue.error && (
            <button className="button button-secondary" onClick={refresh}>
              Retry loading requests
            </button>
          )}
          {queue.loading && (
            <div className="loading-placeholder" role="status">
              Loading requests…
            </div>
          )}
          <div className="request-list" ref={list}>
            {queue.requests.map((request) => (
              <RequestCard
                key={request.id}
                request={request}
                api={api}
                support={support}
                staff={knownStaff}
                onUpdated={queue.edited}
              />
            ))}
          </div>
          {queue.hasMore && (
            <button
              className="button button-secondary"
              aria-disabled={!queue.canLoadMore}
              onClick={() => queue.canLoadMore && queue.loadMore()}
            >
              Load more requests
            </button>
          )}
          {!queue.loading && !queue.requests.length && (
            <div className="empty-state">
              <span className="empty-symbol" aria-hidden="true">
                ○
              </span>
              <h3>{filtered ? "No matching requests" : "No requests yet"}</h3>
              <p>
                {filtered
                  ? "Try a different search or filter."
                  : "Create your first request using the form."}
              </p>
            </div>
          )}
        </section>
        <aside className="panel create-panel" aria-labelledby="create-heading">
          <div className="create-icon" aria-hidden="true">
            +
          </div>
          <h2 id="create-heading">Create request</h2>
          <p className="muted create-intro">
            Describe the problem and support will pick it up.
          </p>
          <CreateRequest
            api={api}
            support={support}
            onCreated={queue.created}
          />
          {support && (
            <div id="staff-management-root">
              <StaffManagement
                api={api}
                onPage={receiveStaff}
                onSaved={(person) => {
                  receiveStaff([person]);
                  queue.staffChanged(person);
                  // A load that started before this save has the old record.
                  reloadStaff();
                }}
              />
              <AccountManagement
                api={api}
                username={username}
                onOwnSessionEnded={onSessionEnded}
              />
            </div>
          )}
        </aside>
      </div>
      <footer className="page-footer">
        <span>Request Tracker</span>
      </footer>
    </main>
  );
}
