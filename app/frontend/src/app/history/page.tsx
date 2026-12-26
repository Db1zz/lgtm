"use client";

import { useEffect, useState, type FormEvent } from "react";
import { AccountControls, useAccount } from "../account-context";

type Summary = {
  id: string;
  cid: string;
  savedAt: string | null;
  username: string | null;
  guest: boolean | null;
  owned: boolean;
};
type Page = { items: Summary[]; total: number; page: number; pageSize: number };
type Snippet = { id: string; cid: string; code: string; output: string; gatewayUrl: string };
type Filters = { cid: string; from: string; to: string };

export default function HistoryPage() {
  const { user, request } = useAccount();
  const [view, setView] = useState<"mine" | "public">("mine");
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState(10);
  const [sort, setSort] = useState("newest");
  const [fields, setFields] = useState<Filters>({ cid: "", from: "", to: "" });
  const [filters, setFilters] = useState(fields);
  const [result, setResult] = useState<Page | null>(null);
  const [selected, setSelected] = useState<Snippet | null>(null);
  const [loading, setLoading] = useState(true);
  const [previewLoading, setPreviewLoading] = useState(false);
  const [deleting, setDeleting] = useState<string | null>(null);
  const [refresh, setRefresh] = useState(0);
  const [error, setError] = useState("");

  useEffect(() => {
    const controller = new AbortController();
    const query = new URLSearchParams({ view, page: String(page), pageSize: String(pageSize), sort });
    for (const [key, value] of Object.entries(filters)) if (value) query.set(key, value);
    async function load() {
      try {
        await Promise.resolve();
        if (controller.signal.aborted) return;
        setLoading(true);
        setError("");
        const response = await fetch(`/api/code/shares?${query}`, { signal: controller.signal, cache: "no-store" });
        if (!response.ok) throw new Error(response.status === 400
          ? "Check the filters and try again." : "Could not load share history.");
        const data = await response.json() as Page;
        if (!controller.signal.aborted) setResult(data);
      } catch (caught) {
        if (!controller.signal.aborted) setError(caught instanceof Error ? caught.message : "Could not load history.");
      } finally {
        if (!controller.signal.aborted) setLoading(false);
      }
    }
    void load();
    return () => controller.abort();
  }, [view, page, pageSize, sort, filters, user, refresh]);

  function applyFilters(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setPage(0);
    setFilters(fields);
  }

  async function preview(id: string) {
    setPreviewLoading(true);
    setError("");
    try {
      const response = await fetch(`/api/code/shares/${encodeURIComponent(id)}`);
      if (!response.ok) throw new Error("Could not load this snippet from IPFS.");
      setSelected(await response.json() as Snippet);
    } catch (caught) {
      setError(caught instanceof Error ? caught.message : "Could not load this snippet.");
    } finally {
      setPreviewLoading(false);
    }
  }

  async function deleteSnippet(id: string) {
    if (!window.confirm(
      "Delete this entry? It may remain available from other IPFS nodes or other shares."
    )) return;
    setDeleting(id);
    setError("");
    try {
      const response = await request(`/api/code/shares/${encodeURIComponent(id)}`, { method: "DELETE" });
      if (!response.ok) {
        throw new Error(response.status === 401
          ? "Your session has expired. Sign in again to delete this entry."
          : response.status === 404
            ? "This entry is no longer available or is not yours."
            : "Could not delete this entry. Please try again.");
      }
      setSelected((current) => current?.id === id ? null : current);
      if (page > 0 && result?.items.length === 1) setPage((current) => current - 1);
      else setRefresh((current) => current + 1);
    } catch (caught) {
      setError(caught instanceof Error ? caught.message : "Could not delete this entry.");
    } finally {
      setDeleting(null);
    }
  }

  const totalPages = result ? Math.max(1, Math.ceil(result.total / pageSize)) : 1;

  return (
    <main className="workspace">
      <header className="topbar history-topbar">
        <div>
          <p className="eyebrow">LGTM Playground</p>
          <h1>Share history</h1>
        </div>
        <div className="run-controls">
          <AccountControls />
          {/* eslint-disable-next-line @next/next/no-html-link-for-pages -- Avoid reviving a disposed Monaco editor. */}
          <a className="panel-button" href="/">Back to playground</a>
        </div>
      </header>
      <section className="history-content">
        <p>Shared snippets are public on IPFS. Your snippets appear first in the public view.</p>
        <div className="history-view">
          <button className="panel-button" type="button" aria-pressed={view === "mine"}
            onClick={() => { setView("mine"); setPage(0); }}>My snippets</button>
          <button className="panel-button" type="button" aria-pressed={view === "public"}
            onClick={() => { setView("public"); setPage(0); }}>All public snippets</button>
        </div>
        <form className="history-filters" onSubmit={applyFilters}>
          <label>CID contains<input value={fields.cid} maxLength={128} pattern="[A-Za-z0-9]*"
            onChange={(event) => setFields({ ...fields, cid: event.target.value })} /></label>
          <label>From (UTC)<input type="date" value={fields.from}
            onChange={(event) => setFields({ ...fields, from: event.target.value })} /></label>
          <label>To (UTC)<input type="date" value={fields.to}
            onChange={(event) => setFields({ ...fields, to: event.target.value })} /></label>
          <button className="panel-button" type="submit">Apply filters</button>
          <label>Sort<select value={sort} onChange={(event) => { setSort(event.target.value); setPage(0); }}>
            <option value="newest">Newest first</option>
            <option value="oldest">Oldest first</option>
            <option value="username">Username A–Z</option>
            <option value="username-desc">Username Z–A</option>
            <option value="cid">CID A–Z</option>
            <option value="cid-desc">CID Z–A</option>
          </select></label>
          <label>Per page<select value={pageSize}
            onChange={(event) => { setPageSize(Number(event.target.value)); setPage(0); }}>
            {[10, 25, 50, 100].map((size) => <option key={size} value={size}>{size}</option>)}
          </select></label>
        </form>
        <p className="history-hint">Older imports have an unknown date and are excluded by date filters.</p>
        {error ? <p className="share-error" role="alert">{error}</p> : null}
        {loading ? <p role="status">Loading history…</p> : result?.items.length ? (
          <ul className="history-list">
            {result.items.map((item) => (
              <li key={item.id}>
                <div>
                  <strong>{item.username ?? "Anonymous"}{item.guest ? " (guest)" : ""}
                    {item.owned ? " · You" : ""}</strong>
                  <span>{item.savedAt ? new Date(item.savedAt).toLocaleString() : "Date unknown"}</span>
                  <code>{item.cid}</code>
                </div>
                <div className="history-actions">
                  <button className="panel-button" type="button" disabled={previewLoading || deleting !== null}
                    onClick={() => preview(item.id)}>View snippet</button>
                  {item.owned ? <button className="panel-button" type="button"
                    disabled={previewLoading || deleting !== null}
                    onClick={() => void deleteSnippet(item.id)}>
                    {deleting === item.id ? "Deleting…" : "Delete"}
                  </button> : null}
                </div>
              </li>
            ))}
          </ul>
        ) : !error ? <p>No snippets found.</p> : null}
        {result ? (
          <div className="history-pagination">
            <button className="panel-button" type="button" disabled={page === 0 || loading}
              onClick={() => setPage((value) => value - 1)}>Previous</button>
            <span>Page {page + 1} of {totalPages} · {result.total} snippets</span>
            <button className="panel-button" type="button" disabled={page + 1 >= totalPages || loading}
              onClick={() => setPage((value) => value + 1)}>Next</button>
          </div>
        ) : null}
        {selected ? (
          <section className="history-preview" aria-label="Snippet preview">
            <h2>Code preview</h2>
            <pre>{selected.code}</pre>
            <h3>Output</h3>
            <pre>{selected.output}</pre>
            <div className="history-view">
              <a className="panel-button" href={`/#share=${encodeURIComponent(selected.id)}`}>Load in editor</a>
              <a className="panel-button" href={selected.gatewayUrl} target="_blank" rel="noreferrer">Open IPFS link</a>
            </div>
          </section>
        ) : null}
      </section>
    </main>
  );
}
