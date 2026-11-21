// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { useState } from 'react';
import type { Api } from '../api';
import { ErrorBox } from '../ErrorBox';

interface Decision { id: string; subject: string; correlationId: string; detectorType: string; matchCount: number; riskScore: number | null; action: string; createdAt: string }
interface AuditRecord { id: string; actor: string; action: string; targetType: string; targetId: string; createdAt: string }

/**
 * D1.2.3: the security auditor's view. Reads only: screening decisions (type, count, score, action) and audit events
 * (who did what to which object). Neither carries prompt text or matched values; the gateway has none to give.
 */
export function AuditPage({ api }: { api: Api }) {
  const [decisions, setDecisions] = useState<Decision[] | null>(null);
  const [events, setEvents] = useState<AuditRecord[] | null>(null);
  const [error, setError] = useState<unknown>(null);

  const load = async () => {
    setError(null);
    const to = new Date(Date.now() + 60_000).toISOString();
    const from = new Date(Date.now() - 24 * 3600_000).toISOString();
    const q = `from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}&limit=100`;
    try {
      setDecisions((await api.get<{ rows: Decision[] }>(`/api/v1/audit/policy-decisions?${q}`)).rows);
      setEvents((await api.get<{ rows: AuditRecord[] }>(`/api/v1/audit/events?${q}`)).rows);
    } catch (e) {
      setError(e);
    }
  };

  return (
    <section>
      <h2>Audit (last 24 hours)</h2>
      <div className="toolbar"><button onClick={() => void load()} data-testid="audit-load">Load</button></div>
      <ErrorBox error={error} />
      {decisions && (
        <table data-testid="audit-decisions">
          <thead><tr><th>time</th><th>detector</th><th>count</th><th>score</th><th>action</th><th>subject</th></tr></thead>
          <tbody>{decisions.map((d) => (
            <tr key={d.id}><td>{d.createdAt}</td><td>{d.detectorType}</td><td>{d.matchCount}</td><td>{d.riskScore ?? ''}</td><td>{d.action}</td><td>{d.subject}</td></tr>
          ))}</tbody>
        </table>
      )}
      {events && (
        <table data-testid="audit-events">
          <thead><tr><th>time</th><th>action</th><th>actor</th><th>target</th></tr></thead>
          <tbody>{events.map((e) => (
            <tr key={e.id}><td>{e.createdAt}</td><td>{e.action}</td><td>{e.actor}</td><td>{e.targetType} {e.targetId}</td></tr>
          ))}</tbody>
        </table>
      )}
    </section>
  );
}
