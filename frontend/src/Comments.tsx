import { useEffect, useEffectEvent, useRef, useState } from "react";
import type { Api, RequestComment, ServiceRequest } from "./types";
import { errorMessage } from "./helpers";
import { useDraft } from "./useDraft";
import { useRequestEntries } from "./useRequestEntries";

export function Comments({
  request,
  api,
  onPosted,
}: {
  request: ServiceRequest;
  api: Api;
  onPosted: (comment: RequestComment) => void;
}) {
  const comments = useRequestEntries<RequestComment>(
    api,
    request.id,
    "comments",
  );
  // Reopening a request can add a comment.
  const reload = useEffectEvent(() => comments.reload());
  useEffect(() => reload(), [request.status]);
  const [saving, setSaving] = useState(false);
  const [text, setText, discardText] = useDraft(`comment:${request.id}`, "");
  const posting = useRef(false);
  const textarea = useRef<HTMLTextAreaElement>(null);
  return (
    <details
      className="request-comments"
      onToggle={(event) => {
        if (event.currentTarget.open && !comments.loaded) void comments.load();
      }}
    >
      <summary>Comments</summary>
      <form
        onSubmit={async (event) => {
          event.preventDefault();
          if (posting.current) return;
          posting.current = true;
          setSaving(true);
          comments.setError("");
          try {
            const created = await api<RequestComment>(
              `/api/requests/${request.id}/comments`,
              { method: "POST", body: JSON.stringify({ body: text }) },
            );
            comments.add(created);
            discardText();
            textarea.current?.focus();
            onPosted(created);
          } catch (failure) {
            comments.setError(
              `Could not add comment: ${errorMessage(failure)}`,
            );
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
            aria-disabled={comments.busy}
            onClick={() => void comments.load()}
          >
            Refresh comments
          </button>
        </div>
      </form>
      <p role="status">
        {comments.busy
          ? "Loading comments…"
          : comments.error ||
            (comments.loaded && !comments.entries.length
              ? "No comments yet."
              : "")}
      </p>
      <ol className="comment-list" aria-label={`Comments on ${request.title}`}>
        {comments.entries.map((comment) => (
          <li className="comment-entry" key={comment.id}>
            <strong>
              {new Date(comment.createdAt).toLocaleString()} ·{" "}
              {comment.authorUsername}
            </strong>
            <p>{comment.body}</p>
          </li>
        ))}
      </ol>
      {comments.hasMore && (
        <button
          className="button button-secondary"
          aria-disabled={comments.busy}
          onClick={() => void comments.load(true)}
        >
          Load older comments
        </button>
      )}
    </details>
  );
}
