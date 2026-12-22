import { useRef, useState } from "react";
import type { Api, Page } from "./types";
import { errorMessage, uniqueById } from "./helpers";

/** Loads a request's comments or history a page at a time, newest first. */
export function useRequestEntries<T extends { id: number }>(
  api: Api,
  requestId: string,
  kind: "comments" | "history",
) {
  const [entries, setEntries] = useState<T[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const lock = useRef(false);
  const reloadAfterLoad = useRef(false);
  // A refresh replaces the list, but keeps what was added while it was loading.
  const addedDuringLoad = useRef<T[]>([]);

  async function load(append = false) {
    if (lock.current) return;
    lock.current = true;
    addedDuringLoad.current = [];
    setBusy(true);
    setError("");
    try {
      const params = new URLSearchParams({ limit: "25" });
      if (append && cursor) params.set("cursor", cursor);
      const page = await api<Page<T>>(
        `/api/requests/${requestId}/${kind}?${params}`,
      );
      const added = addedDuringLoad.current;
      setEntries((previous) =>
        newestFirst([...(append ? previous : added), ...page.items]),
      );
      setCursor(page.nextCursor);
      setLoaded(true);
    } catch (failure) {
      setError(`Could not load ${kind}: ${errorMessage(failure)}`);
    } finally {
      lock.current = false;
      setBusy(false);
      if (reloadAfterLoad.current) {
        reloadAfterLoad.current = false;
        void load();
      }
    }
  }

  return {
    entries,
    hasMore: cursor !== null,
    loaded,
    busy,
    error,
    setError,
    load,
    /** Loads the first page again, after the load in flight if there is one. */
    reload() {
      if (lock.current) reloadAfterLoad.current = true;
      else if (loaded) void load();
    },
    add(entry: T) {
      addedDuringLoad.current.push(entry);
      setEntries((previous) => newestFirst([entry, ...previous]));
    },
  };
}

function newestFirst<T extends { id: number }>(entries: T[]) {
  return uniqueById(entries).sort((a, b) => b.id - a.id);
}
