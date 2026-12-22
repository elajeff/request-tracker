import type { RequestCounts } from "./types";

export function RequestStats({ counts }: { counts: RequestCounts }) {
  return (
    <section className="stats" aria-label="Request summary">
      {(
        [
          [
            "Total requests",
            counts.total,
            "total",
            "Requests visible to your account",
          ],
          ["New", counts.newCount, "new", "Waiting to start"],
          [
            "In progress",
            counts.inProgressCount,
            "progress",
            "Currently being handled",
          ],
          [
            "Resolved",
            counts.resolvedCount,
            "resolved",
            "Completed requests",
          ],
        ] as const
      ).map(([title, count, style, caption]) => (
        <article className={`stat-card stat-${style}`} key={style}>
          <span className="stat-label">{title}</span>
          <strong className="stat-number">{count}</strong>
          <span className="stat-caption">{caption}</span>
        </article>
      ))}
    </section>
  );
}
