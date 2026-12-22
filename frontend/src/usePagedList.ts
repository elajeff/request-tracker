import { useCallback, useEffect, useRef, useState } from "react";

import type { Api, Page } from "./types";
import { errorMessage, uniqueById } from "./helpers";

const SEARCH_DEBOUNCE_MS = 250;

interface Options<T> {
  path: string;
  /** The order the server pages in. */
  compare: (a: T, b: T) => number;
  /** Turns the search box text into the text sent to the server. */
  normalize: (query: string) => string;
  /** Tells whether a saved item still belongs in the list for this search. */
  matches: (item: T, search: string) => boolean;
  loadFailed: string;
  saveFailed: string;
  onPage?: (items: T[]) => void;
  onSaved?: (item: T) => void;
}

/**
 * Loads a searchable, cursor-paged list once the search stops changing,
 * and runs one save at a time. A new search aborts the load in flight, and
 * nothing is saved while a page loads.
 */
export function usePagedList<T extends { id: string }>(
  api: Api,
  {
    path,
    compare,
    normalize,
    matches,
    loadFailed,
    saveFailed,
    onPage,
    onSaved,
  }: Options<T>,
) {
  const [items, setItems] = useState<T[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [query, setQuery] = useState("");
  // The first page loads on mount, so start in the loading state rather than showing "0 shown".
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  // The cursor a failed load used, so "Retry" repeats exactly that request.
  const [retryFrom, setRetryFrom] = useState<string | null | undefined>();
  const inFlight = useRef<AbortController | null>(null);
  // Blocks a second save from a double click before React re-renders.
  const busy = useRef(false);
  const search = normalize(query);

  const load = useCallback(
    async (after: string | null) => {
      if (busy.current) return;
      inFlight.current?.abort();
      const controller = new AbortController();
      inFlight.current = controller;
      setLoading(true);
      setError("");
      setNotice("");
      setRetryFrom(undefined);
      try {
        const params = new URLSearchParams({ limit: "25", q: search });
        if (after) params.set("cursor", after);
        const page = await api<Page<T>>(`${path}?${params}`, {
          signal: controller.signal,
        });
        if (controller.signal.aborted) return;
        setItems((previous) =>
          uniqueById([...(after ? previous : []), ...page.items]).sort(compare),
        );
        setCursor(page.nextCursor);
        onPage?.(page.items);
      } catch (failure) {
        if (controller.signal.aborted) return;
        setError(`${loadFailed}: ${errorMessage(failure)}`);
        setRetryFrom(after);
      } finally {
        if (inFlight.current === controller) setLoading(false);
      }
    },
    [api, path, compare, search, loadFailed, onPage],
  );

  useEffect(() => {
    const timer = window.setTimeout(() => void load(null), SEARCH_DEBOUNCE_MS);
    return () => {
      window.clearTimeout(timer);
      inFlight.current?.abort();
    };
  }, [load]);

  // Runs one change at a time and reports whether it worked.
  async function run(action: () => Promise<void>, success: string) {
    if (busy.current || loading) return false;
    busy.current = true;
    setSaving(true);
    setError("");
    setNotice("");
    setRetryFrom(undefined);
    try {
      await action();
      setNotice(success);
      return true;
    } catch (failure) {
      setError(`${saveFailed}: ${errorMessage(failure)}`);
      return false;
    } finally {
      busy.current = false;
      setSaving(false);
    }
  }

  /** Sends a change that the server answers with the saved item, and shows that item. */
  function save(
    itemPath: string,
    method: string,
    body: object,
    success: string,
  ) {
    return run(async () => {
      const saved = await api<T>(path + itemPath, {
        method,
        body: JSON.stringify(body),
      });
      setItems((previous) =>
        uniqueById([...previous, saved])
          .sort(compare)
          .filter((item) => matches(item, search)),
      );
      onSaved?.(saved);
    }, success);
  }

  return {
    items,
    cursor,
    query,
    search,
    loading,
    saving,
    disabled: loading || saving,
    error,
    notice,
    retryFrom,
    setError,
    load,
    run,
    save,
    changeQuery(text: string) {
      setQuery(text);
      if (normalize(text) === search) return;
      // Clear the old results at once; the effect loads the new ones.
      setCursor(null);
      setItems([]);
      setError("");
      setRetryFrom(undefined);
      setLoading(true);
    },
  };
}
