// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { useState } from 'react';
import type { Api } from '../api';
import { ErrorBox } from '../ErrorBox';

interface ReviewItem {
  id: string; ledgerId: string; reasons: string[]; riskScore: number | null; dataSensitivity: string | null;
  detectorCounts: Record<string, number>; status: string; label: string | null; createdAt: string;
}

const CHOICES: { decision: 'APPROVED' | 'REJECTED'; label: string }[] = [
  { decision: 'APPROVED', label: 'BENIGN' },
  { decision: 'APPROVED', label: 'FALSE_POSITIVE' },
  { decision: 'REJECTED', label: 'PROMPT_INJECTION' },
  { decision: 'REJECTED', label: 'SENSITIVE_DATA' },
  { decision: 'REJECTED', label: 'POLICY_VIOLATION' },
];

/**
 * D1.2.4: the review queue. Items are metadata only (reasons, score, level, detector counts, ledger id). A reviewer
 * picks a closed label; an auditor sees the same list without the buttons, and the gateway refuses a decision anyway.
 */
export function ReviewPage({ api, canDecide }: { api: Api; canDecide: boolean }) {
  const [items, setItems] = useState<ReviewItem[] | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const load = async () => {
    setError(null);
    try {
      setItems((await api.get<{ items: ReviewItem[] }>('/api/v1/review-queue?status=PENDING&limit=50')).items);
    } catch (e) {
      setError(e);
    }
  };

  const decide = async (id: string, decision: string, label: string) => {
    setError(null);
    try {
      await api.request('POST', `/api/v1/review-queue/${id}/decision`, { decision, label });
      setNotice(`${decision} as ${label}`);
      await load();
    } catch (e) {
      setError(e);
    }
  };

  return (
    <section>
      <h2>Review queue</h2>
      <div className="toolbar"><button onClick={() => void load()} data-testid="review-load">Load pending</button></div>
      <ErrorBox error={error} />
      {notice && <div className="ok" data-testid="review-notice">{notice}</div>}
      {items && (
        <table data-testid="review-table">
          <thead><tr><th>time</th><th>reasons</th><th>score</th><th>level</th><th>detectors</th><th>ledger id</th>{canDecide && <th>decide</th>}</tr></thead>
          <tbody>{items.map((i) => (
            <tr key={i.id}>
              <td>{i.createdAt}</td><td>{i.reasons.join(', ')}</td><td>{i.riskScore ?? ''}</td><td>{i.dataSensitivity ?? ''}</td>
              <td>{Object.entries(i.detectorCounts).map(([k, v]) => `${k}×${v}`).join(' ')}</td><td>{i.ledgerId}</td>
              {canDecide && <td>{CHOICES.map((c) => (
                <button key={c.label} onClick={() => void decide(i.id, c.decision, c.label)}>{c.label}</button>
              ))}</td>}
            </tr>
          ))}</tbody>
        </table>
      )}
    </section>
  );
}
