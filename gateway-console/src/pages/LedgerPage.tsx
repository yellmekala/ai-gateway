// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { useCallback, useEffect, useState } from 'react';
import { STATUSES, type Api, type LedgerPage as Page, type LedgerRow } from '../api';
import { ErrorBox } from '../ErrorBox';
import { int, shortId, time, usd } from '../format';

/** Highlights for the outcomes an operator must be able to find: blocked, cached, unknown. */
const GROUPS: Record<string, string[]> = {
  Blocked: ['BUDGET_BLOCKED', 'RISK_BLOCKED', 'SENSITIVITY_BLOCKED'],
  Cached: ['CACHE_HIT_EXACT', 'CACHE_HIT_SEMANTIC'],
  Unknown: ['UNKNOWN_OUTCOME', 'PARTIAL_STREAM'],
};

/**
 * Plan 9.4: the ledger explorer. Bounded by the gateway (31 days, 200 rows a page, keyset cursor); the console only
 * chooses inside those bounds. No text is shown because the ledger holds none.
 */
export function LedgerPage({ api }: { api: Api }) {
  const [hours, setHours] = useState(24);
  const [selected, setSelected] = useState<string[]>([]);
  const [rows, setRows] = useState<LedgerRow[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [detail, setDetail] = useState<Record<string, unknown> | null>(null);

  const query = useCallback(
    (after: string | null) => {
      const to = new Date(Date.now() + 60_000);
      const from = new Date(to.getTime() - hours * 3_600_000);
      const q = new URLSearchParams({ from: from.toISOString(), to: to.toISOString(), limit: '50' });
      selected.forEach((s) => q.append('status', s));
      if (after) q.set('cursor', after);
      return api.get<Page>(`/api/v1/invocations?${q}`);
    },
    [api, hours, selected],
  );

  const load = useCallback(async () => {
    setError(null);
    try {
      const page = await query(null);
      setRows(page.rows);
      setCursor(page.nextCursor ?? null);
    } catch (e) {
      setError(e);
    }
  }, [query]);

  useEffect(() => {
    void load();
  }, [load]);

  const more = async () => {
    try {
      const page = await query(cursor);
      setRows((r) => [...r, ...page.rows]);
      setCursor(page.nextCursor ?? null);
    } catch (e) {
      setError(e);
    }
  };

  const toggle = (s: string) => setSelected((cur) => (cur.includes(s) ? cur.filter((x) => x !== s) : [...cur, s]));
  const group = (g: string[]) => setSelected(g);

  return (
    <section>
      <h2>Ledger explorer</h2>
      <div className="toolbar">
        <label>Range <select value={hours} onChange={(e) => setHours(Number(e.target.value))}>
          <option value={1}>1 hour</option><option value={24}>24 hours</option><option value={168}>7 days</option><option value={744}>31 days</option>
        </select></label>
        {Object.entries(GROUPS).map(([name, g]) => <button key={name} onClick={() => group(g)} data-testid={`group-${name}`}>{name}</button>)}
        <button onClick={() => setSelected([])}>All statuses</button>
      </div>
      <details>
        <summary>Statuses ({selected.length === 0 ? 'all' : selected.length})</summary>
        <div className="checks">{STATUSES.map((s) => (
          <label key={s}><input type="checkbox" checked={selected.includes(s)} onChange={() => toggle(s)} /> {s}</label>
        ))}</div>
      </details>
      <ErrorBox error={error} />
      <table data-testid="ledger-table">
        <thead><tr><th>Time (UTC)</th><th>Id</th><th>Status</th><th>Certainty</th><th>Task</th><th>Model</th><th>In</th><th>Out</th><th>Cost</th><th>Cache</th><th>ms</th></tr></thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.id} onClick={async () => {
              try { setDetail(await api.get(`/api/v1/invocations/${r.id}`)); } catch (e) { setError(e); }
            }} className="clickable">
              <td>{time(r.createdAt)}</td><td title={r.id}>{shortId(r.id)}</td>
              <td><span className={`status s-${r.status}`}>{r.status}</span></td><td>{r.executionCertainty}</td>
              <td>{r.taskClass}</td><td>{r.modelKey ?? '—'}{r.fallback ? ' (fallback)' : ''}</td>
              <td>{int(r.inputTokens)}</td><td>{int(r.outputTokens)}</td><td>{usd(r.actualCostUsd)}</td>
              <td>{r.cacheTier ?? '—'}</td><td>{r.gatewayLatencyMs}</td>
            </tr>
          ))}
        </tbody>
      </table>
      {rows.length === 0 && !error && <p className="muted">No rows in this range.</p>}
      {cursor && <button onClick={() => void more()}>Load older</button>}
      {detail && (
        <div className="panel" data-testid="ledger-detail">
          <button className="close" onClick={() => setDetail(null)}>×</button>
          <h3>Invocation</h3>
          <pre>{JSON.stringify(detail, null, 2)}</pre>
        </div>
      )}
    </section>
  );
}
