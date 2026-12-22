import { useCallback, useEffect, useRef, useState } from "react";
import type {
  Api,
  RequestCounts,
  RequestQueuePage,
  RequestStatus,
  ServiceRequest,
  SupportStaff,
} from "./types";
import { errorMessage, uniqueById } from "./helpers";

export interface QueueFilters {
  query: string;
  /** A staff ID, "unassigned", or "" for everyone. */
  staff: string;
  status: string;
  /** "urgent", or "" for all requests. */
  urgency: string;
}

const emptyCounts: RequestCounts = {
  total: 0,
  newCount: 0,
  inProgressCount: 0,
  resolvedCount: 0,
};

const countKey = {
  NEW: "newCount",
  IN_PROGRESS: "inProgressCount",
  RESOLVED: "resolvedCount",
} as const satisfies Record<RequestStatus, keyof RequestCounts>;

export const anyFilterSet = (filters: QueueFilters) =>
  Object.values(filters).some(Boolean);

const PAGE_SIZE = 25;
// The most the server sends at once.
const MAX_PAGE_SIZE = 100;

function queuePath(
  filters: QueueFilters,
  cursor: string | null,
  limit = PAGE_SIZE,
) {
  const params = new URLSearchParams({
    limit: String(limit),
    q: filters.query.trim(),
  });
  if (filters.staff === "unassigned") params.set("unassigned", "true");
  else if (filters.staff) params.set("staffId", filters.staff);
  if (filters.status) params.set("status", filters.status);
  if (filters.urgency) params.set("urgent", "true");
  if (cursor) params.set("cursor", cursor);
  return `/api/requests?${params}`;
}

/**
 * Loads the request queue for the given filters, 250 ms after they stop changing.
 * Changing the filters or unmounting aborts the request in flight, so a slow old
 * response can never replace a newer one.
 */
export function useRequestQueue(
  api: Api,
  current: QueueFilters,
  onConnection: (connected: boolean) => void,
) {
  const [requests, setRequests] = useState<ServiceRequest[]>([]);
  const [counts, setCounts] = useState(emptyCounts);
  const [cursor, setCursor] = useState<string | null>(null);
  const [loadedFilters, setLoadedFilters] = useState<QueueFilters | null>(null);
  // The first page loads on mount, so start in the loading state rather than showing "No requests yet".
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  // Everyone seen as an assignee, kept after unassignment so they stay
  // selectable even when they are not on the loaded staff page.
  const [assignees, setAssignees] = useState<SupportStaff[]>([]);
  const inFlight = useRef<AbortController | null>(null);
  // Bumped on every local edit. A page requested before an edit is discarded
  // and fetched again, so it cannot put old field values back.
  const revision = useRef(0);
  const latestFilters = useRef(current);
  // A refresh can load a save before the save's response arrives. Saves check
  // this list, not the card's older copy, so they aren't applied twice.
  const latestRequests = useRef(requests);
  // False while pages still to load can hold urgent requests.
  const allUrgentLoaded = useRef(true);

  const fetchPage = useCallback(
    async (
      filters: QueueFilters,
      after: string | null,
      background?: { limit: number; stillWanted: () => boolean },
    ) => {
      inFlight.current?.abort();
      const controller = new AbortController();
      inFlight.current = controller;
      if (!background) {
        setLoading(true);
        setError("");
      }
      try {
        const load = (path: string) =>
          api<RequestQueuePage>(path, { signal: controller.signal });
        // Once the cursor is past the urgent requests, one that turns urgent
        // sorts before it, so Load more asks for the urgent ones again.
        const loadBoth = () =>
          Promise.all([
            load(queuePath(filters, after, background?.limit)),
            after && allUrgentLoaded.current
              ? load(queuePath({ ...filters, urgency: "urgent" }, null))
              : null,
          ]);
        let startedAt = revision.current;
        let [page, urgentPage] = await loadBoth();
        // Fetch the same page again if the user edited something meanwhile.
        while (!controller.signal.aborted && startedAt !== revision.current) {
          startedAt = revision.current;
          [page, urgentPage] = await loadBoth();
        }
        if (controller.signal.aborted) return;
        if (background && !background.stillWanted()) return;
        setError("");
        setRequests((previous) => {
          if (!after) return page.items;
          const loaded = new Set(previous.map((item) => item.id));
          const turnedUrgent =
            urgentPage?.items.filter((item) => !loaded.has(item.id)) ?? [];
          return uniqueById([
            ...previous.filter((item) => item.urgent),
            ...turnedUrgent,
            ...previous.filter((item) => !item.urgent),
            ...page.items,
          ]);
        });
        setCounts(page.counts);
        setCursor(page.nextCursor);
        // Urgent requests come first, so one that isn't urgent is past them all.
        // Taken from the server's page, as a save can clear urgent on a card.
        allUrgentLoaded.current =
          page.nextCursor === null || page.items.some((item) => !item.urgent);
        setLoadedFilters(filters);
        setAssignees((previous) =>
          uniqueById([
            ...previous,
            ...[...page.items, ...(urgentPage?.items ?? [])].flatMap((item) =>
              item.assigneeId
                ? [
                    {
                      id: item.assigneeId,
                      name: item.assignee ?? "",
                      active: item.assigneeActive === true,
                    },
                  ]
                : [],
            ),
          ]),
        );
        onConnection(true);
      } catch (failure) {
        if (controller.signal.aborted) return;
        setError(`Could not load requests: ${errorMessage(failure)}`);
        onConnection(false);
      } finally {
        if (inFlight.current === controller) setLoading(false);
      }
    },
    [api, onConnection],
  );

  // Only the dashboard reports failures, so clear the status when it goes away.
  useEffect(() => () => onConnection(true), [onConnection]);

  useEffect(() => {
    const timer = window.setTimeout(() => void fetchPage(current, null), 250);
    return () => {
      window.clearTimeout(timer);
      inFlight.current?.abort();
    };
  }, [fetchPage, current]);

  useEffect(() => {
    latestFilters.current = current;
    latestRequests.current = requests;
  });

  // Cards are memoised, so this has to stay the same function between renders.
  const edited = useCallback(
    (before: ServiceRequest, fields: Partial<ServiceRequest>) => {
      revision.current++;
      const loaded = latestRequests.current.find(
        (item) => item.id === before.id,
      )?.status;
      // The card stays put until the list reloads, so it doesn't vanish while being worked on.
      setRequests((previous) =>
        previous.map((item) =>
          item.id === before.id ? { ...item, ...fields } : item,
        ),
      );
      const after = fields.status;
      if (after && loaded && after !== loaded) {
        setCounts((previous) => ({
          ...previous,
          [countKey[loaded]]: previous[countKey[loaded]] - 1,
          [countKey[after]]: previous[countKey[after]] + 1,
        }));
      }
    },
    [],
  );

  return {
    requests,
    assignees,
    counts,
    loading,
    error,
    hasMore: cursor !== null,
    canLoadMore: cursor !== null && !loading && loadedFilters === current,
    refresh: () => void fetchPage(current, null),
    loadMore: () => void fetchPage(current, cursor),
    /**
     * Loads everything on the page again without the loading message. Returns false if it can't
     * now. The answer is dropped if `stillWanted` is false by the time it arrives.
     */
    refreshInBackground(stillWanted: () => boolean) {
      if (
        loading ||
        loadedFilters !== current ||
        requests.length > MAX_PAGE_SIZE
      )
        return false;
      const limit = Math.max(PAGE_SIZE, requests.length);
      void fetchPage(current, null, { limit, stillWanted });
      return true;
    },
    edited,
    created(item: ServiceRequest) {
      revision.current++;
      const filters = latestFilters.current;
      if (anyFilterSet(filters) || !allUrgentLoaded.current) {
        // A new request may not match the filters, or may belong below urgent
        // ones that aren't loaded. The server decides that.
        void fetchPage(filters, null);
        return;
      }
      if (latestRequests.current.some((known) => known.id === item.id)) return;
      // Urgent requests stay first, as in the server's order.
      setRequests((previous) => [
        ...previous.filter((known) => known.urgent),
        item,
        ...previous.filter((known) => !known.urgent),
      ]);
      setCounts((previous) => ({
        ...previous,
        total: previous.total + 1,
        newCount: previous.newCount + 1,
      }));
    },
    staffChanged(person: SupportStaff) {
      revision.current++;
      setAssignees((previous) =>
        previous.map((known) => (known.id === person.id ? person : known)),
      );
      setRequests((previous) =>
        previous.map((item) =>
          item.assigneeId === person.id
            ? { ...item, assignee: person.name, assigneeActive: person.active }
            : item,
        ),
      );
    },
  };
}
