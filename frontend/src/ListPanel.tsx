import type { ReactNode } from "react";

import type { usePagedList } from "./usePagedList";

/** The search box, messages and paging buttons around the rows of a paged list. */
export function ListPanel<T extends { id: string }>({
  list,
  name,
  savingName = name,
  rowsLabel,
  empty,
  children,
}: {
  list: ReturnType<typeof usePagedList<T>>;
  name: string;
  savingName?: string;
  rowsLabel: string;
  /** Shown when the list is empty without a search. */
  empty?: string;
  children: ReactNode;
}) {
  const { items, cursor, search, loading, saving, disabled, retryFrom, load } =
    list;
  const emptyText = search ? `No matching ${name}.` : empty;
  return (
    <>
      <label className="form-field">
        <span>Search {name}</span>
        <input
          type="search"
          value={list.query}
          disabled={saving}
          onChange={(event) => list.changeQuery(event.target.value)}
        />
      </label>
      {list.error && (
        <p className="notice" role="alert">
          {list.error}
        </p>
      )}
      <p className="muted" role="status">
        {loading
          ? `Loading ${name}...`
          : saving
            ? `Saving ${savingName}...`
            : `${items.length} ${name} shown.${cursor ? ` More ${name} are available.` : ""}`}
      </p>
      {list.notice && (
        <p className="notice" role="status">
          {list.notice}
        </p>
      )}
      {emptyText &&
        !loading &&
        !list.error &&
        !items.length &&
        (!search || cursor === null) && <p className="muted">{emptyText}</p>}
      <div aria-label={rowsLabel} aria-busy={disabled}>
        {children}
      </div>
      {cursor && (
        <button
          className="button button-secondary"
          aria-disabled={disabled}
          onClick={() => !disabled && void load(cursor)}
        >
          Load more {name}
        </button>
      )}
      {retryFrom !== undefined && (
        <button
          className="button button-secondary"
          aria-disabled={disabled}
          onClick={() => !disabled && void load(retryFrom)}
        >
          Retry loading {name}
        </button>
      )}
      <button
        className="button button-secondary"
        aria-disabled={disabled}
        onClick={() => !disabled && void load(null)}
      >
        Refresh {name}
      </button>
    </>
  );
}
