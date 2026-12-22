import { useRef, useState } from "react";
import type { Api, Page, RequestComment, ServiceRequest } from "./types";
import { errorMessage, uniqueById } from "./helpers";
import { useDraft } from "./useDraft";

export function Comments({
  request,
  api,
  onPosted,
}: {
  request: ServiceRequest;
  api: Api;
  onPosted: (comment: RequestComment) => void;
}) {
  const [comments, setComments] = useState<RequestComment[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [busy, setBusy] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const [text, setText, discardText] = useDraft(`comment:${request.id}`, "");
  const lock = useRef(false);
  const posting = useRef(false);
  const textarea = useRef<HTMLTextAreaElement>(null);
  async function load(append = false) {
    if (lock.current) return;
    lock.current = true;
    setBusy(true);
    setError("");
    const existingIds = new Set(comments.map((comment) => comment.id));
    try {
      const params = new URLSearchParams({ limit: "25" });
      if (append && cursor) params.set("cursor", cursor);
      const page = await api<Page<RequestComment>>(
        `/api/requests/${request.id}/comments?${params}`,
      );
      setComments((previous) => {
        // Refresh replaces older pages but keeps posts saved during this fetch.
        const kept = append
          ? previous
          : previous.filter((comment) => !existingIds.has(comment.id));
        return uniqueById([...kept, ...page.items]).sort((a, b) => b.id - a.id);
      });
      setCursor(page.nextCursor);
      setLoaded(true);
    } catch (failure) {
      setError(`Could not load comments: ${errorMessage(failure)}`);
    } finally {
      lock.current = false;
      setBusy(false);
    }
  }
  return (
    <details
      className="request-comments"
      onToggle={(event) => {
        if (event.currentTarget.open && !loaded) void load();
      }}
    >
      <summary>Comments</summary>
      <form
        onSubmit={async (event) => {
          event.preventDefault();
          if (posting.current) return;
          posting.current = true;
          setSaving(true);
          setError("");
          try {
            const created = await api<RequestComment>(
              `/api/requests/${request.id}/comments`,
              { method: "POST", body: JSON.stringify({ body: text }) },
            );
            setComments((previous) =>
              uniqueById([created, ...previous]).sort((a, b) => b.id - a.id),
            );
            discardText();
            textarea.current?.focus();
            onPosted(created);
          } catch (failure) {
            setError(`Could not add comment: ${errorMessage(failure)}`);
          } finally {
            posting.current = false;
            setSaving(false);
          }
        }}
      >
        <label className="form-field">
          <span>New comment</span>
          <textarea
            ref={textarea}
            maxLength={2000}
            rows={3}
            value={text}
            readOnly={saving}
            onChange={(event) => setText(event.target.value)}
          />
          <small className="field-hint">{text.length} / 2000</small>
        </label>
        <div className="edit-actions">
          <button
            className="button button-primary"
            disabled={!text.trim()}
            aria-disabled={saving}
          >
            Add comment
          </button>
          <button
            type="button"
            className="button button-secondary"
            aria-disabled={busy}
            onClick={() => void load()}
          >
            Refresh comments
          </button>
        </div>
      </form>
      <p role="status">
        {busy
          ? "Loading comments…"
          : error || (loaded && !comments.length ? "No comments yet." : "")}
      </p>
      <ol className="comment-list" aria-label={`Comments on ${request.title}`}>
        {comments.map((comment) => (
          <li className="comment-entry" key={comment.id}>
            <strong>
              {new Date(comment.createdAt).toLocaleString()} ·{" "}
              {comment.authorUsername}
            </strong>
            <p>{comment.body}</p>
          </li>
        ))}
      </ol>
      {cursor && (
        <button
          className="button button-secondary"
          aria-disabled={busy}
          onClick={() => void load(true)}
        >
          Load older comments
        </button>
      )}
    </details>
  );
}
