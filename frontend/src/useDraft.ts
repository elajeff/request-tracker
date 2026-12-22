import { useState } from "react";

// Kept outside the components, because a refresh can take a card off the page
// and an expired session takes the whole dashboard.
const drafts = new Map<string, unknown>();
let owner: string | null = null;

/** Drops the unsent text unless it was typed by this user. */
export function keepDraftsFor(userId: string | null) {
  if (userId !== owner) drafts.clear();
  owner = userId;
}

/** Like useState, but unsent text is still there when the form comes back. */
export function useDraft<T>(key: string, initial: T) {
  const [draft, setDraft] = useState(
    () => (drafts.get(key) as T | undefined) ?? initial,
  );
  function change(next: T) {
    drafts.set(key, next);
    setDraft(next);
  }
  function discard() {
    drafts.delete(key);
    setDraft(initial);
  }
  return [draft, change, discard] as const;
}
