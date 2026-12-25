import { useEffect, useEffectEvent, useRef, useState } from "react";
import type { Api, Page, ServiceRequest } from "./types";
import { errorMessage, uniqueById } from "./helpers";

/**
 * Loads a request's comments or history a page at a time, newest first. Other
 * people add to them too, so the first page loads again each time the list comes
 * into view and each time the request itself is loaded or saved.
 */
export function useRequestEntries<T extends { id: number }>(
  api: Api,
  request: ServiceRequest,
  kind: "comments" | "history",
  cardOpen: boolean,
) {
  const [open, setOpen] = useState(false);
  const [entries, setEntries] = useState<T[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const lock = useRef(false);
  const reloadAfterLoad = useRef(false);
  // A refresh replaces the list, but keeps what was added while it was loading.
  const addedDuringLoad = useRef<T[]>([]);

  async function load(append = false, keepOlder = false) {
    if (lock.current) return;
    lock.current = true;
    addedDuringLoad.current = [];
    setBusy(true);
    setError("");
    try {
      const params = new URLSearchParams({ limit: "25" });
      if (append && cursor) params.set("cursor", cursor);
      const page = await api<Page<T>>(
        `/api/requests/${request.id}/${kind}?${params}`,
      );
      const added = addedDuringLoad.current;
      // Older entries can stay if the page reaches one of them, as nothing is
      // missing in between. The cursor for the next older ones then stays too.
      const oldest = page.items.at(-1)?.id;
      const joined = keepOlder && entries.some((entry) => entry.id === oldest);
      setEntries((previous) =>
        newestFirst([...(append || joined ? previous : added), ...page.items]),
      );
      if (!joined) setCursor(page.nextCursor);
      setLoaded(true);
    } catch (failure) {
      setError(`Could not load ${kind}: ${errorMessage(failure)}`);
    } finally {
      lock.current = false;
      setBusy(false);
      if (reloadAfterLoad.current) {
        reloadAfterLoad.current = false;
        void load(false, true);
      }
    }
  }

  const reload = useEffectEvent(() => {
    if (lock.current) reloadAfterLoad.current = true;
    else void load(false, true);
  });
  const visible = cardOpen && open;
  useEffect(() => {
    if (visible) reload();
  }, [visible, request]);

  return {
    setOpen,
    entries,
    hasMore: cursor !== null,
    loaded,
    busy,
    error,
    setError,
    load,
    add(entry: T) {
      addedDuringLoad.current.push(entry);
      setEntries((previous) => newestFirst([entry, ...previous]));
    },
  };
}

function newestFirst<T extends { id: number }>(entries: T[]) {
  return uniqueById(entries).sort((a, b) => b.id - a.id);
}
