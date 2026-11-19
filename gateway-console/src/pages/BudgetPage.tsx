// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { useState } from 'react';
import type { Api, BudgetView } from '../api';
import { ErrorBox } from '../ErrorBox';
import { int, usd } from '../format';

/**
 * Plan 9.3: budget administration through the protected API. The tenant here is the target of an operator action,
 * not the caller's identity; the gateway records the caller from the token in its audit trail, as for any client.
 */
export function BudgetPage({ api, defaultTenant }: { api: Api; defaultTenant: string }) {
  const [tenant, setTenant] = useState(defaultTenant);
  const [view, setView] = useState<BudgetView | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [saved, setSaved] = useState<string | null>(null);
  const [form, setForm] = useState({ tokenLimit: '', costCeilingUsd: '', windowSeconds: '86400', enforcement: 'HARD_STOP' });

  const load = async () => {
    setError(null);
    setSaved(null);
    try {
      const v = await api.get<BudgetView>(`/api/v1/admin/budgets/${encodeURIComponent(tenant)}`);
      setView(v);
      setForm({
        tokenLimit: v.tokenLimit == null ? '' : String(v.tokenLimit),
        costCeilingUsd: v.costCeilingUsd == null ? '' : String(v.costCeilingUsd),
        windowSeconds: String(v.windowSeconds),
        enforcement: v.enforcement,
      });
    } catch (e) {
      setError(e);
    }
  };

  const save = async () => {
    setError(null);
    setSaved(null);
    try {
      const body = {
        tokenLimit: form.tokenLimit === '' ? null : Number(form.tokenLimit),
        // Sent as the string the operator typed: the gateway parses it as a decimal, never a float.
        costCeilingUsd: form.costCeilingUsd === '' ? null : form.costCeilingUsd,
        windowSeconds: Number(form.windowSeconds),
        enforcement: form.enforcement,
      };
      setView(await api.request<BudgetView>('PUT', `/api/v1/admin/budgets/${encodeURIComponent(tenant)}`, body));
      setSaved('Saved and audited (BUDGET_LIMIT_CHANGED).');
    } catch (e) {
      setError(e);
    }
  };

  return (
    <section>
      <h2>Budgets</h2>
      <div className="toolbar">
        <label>Tenant <input value={tenant} onChange={(e) => setTenant(e.target.value)} data-testid="budget-tenant" /></label>
        <button onClick={() => void load()} data-testid="budget-load">Load</button>
      </div>
      <ErrorBox error={error} />
      {saved && <div className="ok" data-testid="budget-saved">{saved}</div>}
      {view && (
        <>
          <div className="tiles">
            <div className="tile"><div className="muted">Settled</div><div className="big">{int(view.settledTokens)} tok</div><div>{usd(view.settledCostUsd)}</div></div>
            <div className="tile"><div className="muted">Reserved (in flight)</div><div className="big">{int(view.reservedTokens)} tok</div><div>{usd(view.reservedCostUsd)}</div></div>
            <div className="tile"><div className="muted">Available</div><div className="big" data-testid="budget-available">{int(view.availableTokens)} tok</div><div>{usd(view.availableCostUsd)}</div></div>
            <div className="tile"><div className="muted">Window</div><div>{view.windowStart}</div><div>resets {view.resetsAt}</div></div>
          </div>
          <h3>Limit</h3>
          <div className="form">
            <label>Token limit <input value={form.tokenLimit} onChange={(e) => setForm({ ...form, tokenLimit: e.target.value })} data-testid="budget-token-limit" /></label>
            <label>Cost ceiling (USD) <input value={form.costCeilingUsd} onChange={(e) => setForm({ ...form, costCeilingUsd: e.target.value })} /></label>
            <label>Window (s) <input value={form.windowSeconds} onChange={(e) => setForm({ ...form, windowSeconds: e.target.value })} /></label>
            <label>Enforcement <select value={form.enforcement} onChange={(e) => setForm({ ...form, enforcement: e.target.value })}>
              <option>HARD_STOP</option><option>ALERT_ONLY</option></select></label>
            <button onClick={() => void save()} data-testid="budget-save">Save limit</button>
          </div>
          <p className="muted">Available = limit − settled − reservations. Reservations protect capacity; they are not billed usage.</p>
        </>
      )}
    </section>
  );
}
