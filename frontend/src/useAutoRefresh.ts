import { useEffect, useEffectEvent } from "react";

const CHECK_EVERY_MS = 5_000;
const REFRESH_AFTER_MS = 30_000;
// A forgotten page would otherwise never let its session expire or the demo's
// server shut down.
const IDLE_AFTER_MS = 10 * 60_000;

/**
 * Calls `refresh` every 30 seconds while the page is visible and in use. If it
 * returns false, because this isn't a good moment, it is called again 5 seconds later.
 */
export function useAutoRefresh(refresh: () => boolean) {
  const tryRefresh = useEffectEvent(refresh);
  useEffect(() => {
    let refreshedAt = Date.now();
    let usedAt = Date.now();
    const used = () => {
      usedAt = Date.now();
    };
    const timer = window.setInterval(() => {
      const now = Date.now();
      if (
        !document.hidden &&
        now - usedAt < IDLE_AFTER_MS &&
        now - refreshedAt >= REFRESH_AFTER_MS &&
        tryRefresh()
      )
        refreshedAt = now;
    }, CHECK_EVERY_MS);
    window.addEventListener("pointermove", used);
    window.addEventListener("pointerdown", used);
    window.addEventListener("keydown", used);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener("pointermove", used);
      window.removeEventListener("pointerdown", used);
      window.removeEventListener("keydown", used);
    };
  }, []);
}
