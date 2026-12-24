import { useCallback, useEffect, useRef, useState } from "react";
import type { Api, SessionView } from "./types";
import { keepDraftsFor } from "./useDraft";

const CONNECTING = "Connecting…";
const STILL_CONNECTING =
  "Still connecting. If the server was idle, it can take about 15 seconds to start.";
const CONNECT_FAILED = "Could not connect. Use Retry connection.";

// The tabs of a browser share one session cookie, so signing in or out in one
// changes the user of all of them.
const otherTabs = new BroadcastChannel("session");

export function useSession() {
  const [session, setSession] = useState<SessionView | null>(null);
  const [notice, setNotice] = useState(CONNECTING);
  // Bumped when the session ends. The dashboard is keyed on it so private state is
  // dropped, and responses started under an older session are ignored.
  const [generation, setGeneration] = useState(0);
  const epoch = useRef(0);
  const current = useRef<SessionView | null>(null);
  const refreshSequence = useRef(0);
  const clear = useCallback((message: string) => {
    epoch.current++;
    setGeneration(epoch.current);
    current.current = null;
    setSession(null);
    setNotice(message);
  }, []);
  const refresh = useCallback(async () => {
    const sequence = ++refreshSequence.current;
    const startedIn = epoch.current;
    try {
      const response = await fetch("/api/session", {
        credentials: "same-origin",
        cache: "no-store",
      });
      if (sequence !== refreshSequence.current || startedIn !== epoch.current)
        return;
      if (!response.ok) throw new Error();
      const loaded: SessionView = await response.json();
      if (sequence !== refreshSequence.current || startedIn !== epoch.current)
        return;
      if (current.current?.user && current.current.user.id !== loaded.user?.id)
        clear("Your session ended. Sign in again.");
      if (loaded.user) keepDraftsFor(loaded.user.id);
      current.current = loaded;
      setSession(loaded);
      setNotice((previous) =>
        [CONNECTING, STILL_CONNECTING, CONNECT_FAILED].includes(previous)
          ? "Enter your username and password."
          : previous,
      );
    } catch {
      if (sequence === refreshSequence.current && startedIn === epoch.current) {
        if (!current.current?.user) {
          current.current = null;
          setSession(null);
        }
        setNotice(CONNECT_FAILED);
      }
    }
  }, [clear]);
  /** Loads the new session after signing in or out, here and in the other tabs. */
  const userChanged = useCallback(
    async (message: string) => {
      clear(message);
      await refresh();
      // Last, because the server stores the new CSRF token on the first refresh
      // and answers 500 if two tabs ask for it at once.
      otherTabs.postMessage(null);
    },
    [clear, refresh],
  );
  /**
   * Refreshes while the sign-in page shows "Connecting…". Returns false if the
   * server can't be reached.
   */
  const connect = useCallback(async () => {
    setNotice(CONNECTING);
    await refresh();
    return current.current !== null;
  }, [refresh]);
  const api: Api = useCallback(
    async <T>(path: string, options: RequestInit = {}): Promise<T> => {
      const startedIn = epoch.current;
      const headers = new Headers(options.headers);
      if (
        options.method &&
        !["GET", "HEAD"].includes(options.method) &&
        current.current
      ) {
        headers.set(current.current.csrfHeaderName, current.current.csrfToken);
      }
      if (options.body && !headers.has("Content-Type"))
        headers.set("Content-Type", "application/json");
      const response = await fetch(path, {
        ...options,
        headers,
        credentials: "same-origin",
      }).catch(() => {
        throw new Error(
          "No answer from the server. Check your connection and try again.",
        );
      });
      if (startedIn !== epoch.current)
        throw new Error("Session changed; response ignored.");
      if (response.status === 401 && path !== "/api/session/login") {
        clear("Your session ended. Sign in again.");
        void refresh();
        throw new Error("Sign in required.");
      }
      if (response.status === 403 && current.current?.user) await refresh();
      const text = await response.text();
      if (startedIn !== epoch.current)
        throw new Error("Session changed; response ignored.");
      if (!response.ok) {
        let message = `The server had a problem (${response.status}). Try again in a moment.`;
        try {
          const body = JSON.parse(text);
          message = body.detail ?? body.title ?? message;
        } catch {
          /* Error pages from Tomcat and proxies are HTML. */
        }
        throw new Error(message, { cause: response.status });
      }
      return (text ? JSON.parse(text) : undefined) as T;
    },
    [clear, refresh],
  );
  useEffect(() => {
    // refresh only sets state after the response arrives; the rule cannot see past the await.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void refresh();
    const onUserChanged = () => void refresh();
    otherTabs.addEventListener("message", onUserChanged);
    return () => otherTabs.removeEventListener("message", onUserChanged);
  }, [refresh]);
  useEffect(() => {
    if (notice !== CONNECTING) return;
    const timer = window.setTimeout(() => setNotice(STILL_CONNECTING), 2000);
    return () => window.clearTimeout(timer);
  }, [notice]);
  return {
    session,
    notice,
    setNotice,
    userChanged,
    refresh,
    connect,
    api,
    generation,
  };
}
