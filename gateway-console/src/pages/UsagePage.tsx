// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { useCallback, useEffect, useState } from 'react';
import type { Api, Rollup } from '../api';
import { BarChart } from '../BarChart';
import { ErrorBox } from '../ErrorBox';
import { byBucket, byStatus, int, usd } from '../format';

const RANGES = { '24h': 24, '7d': 24 * 7, '30d': 24 * 30 } as const;
type RangeKey = keyof typeof RANGES;

/** Plan 9.2: usage and cost for the caller's tenant, from the gateway's SQL rollups over the ledger. */
export function UsagePage({ api }: { api: Api }) {
  const [range, setRange] = useState<RangeKey>('24h');
  const [data, setData] = useState<Rollup | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [loading, setLoading] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const hours = RANGES[range];
      const granularity = hours > 48 ? 'DAY' : 'HOUR';
      const unit = granularity === 'DAY' ? 86_400_000 : 3_600_000;
      const to = new Date(Math.ceil((Date.now() + 1) / unit) * unit);
      const from = new Date(to.getTime() - hours * 3_600_000);
      const q = new URLSearchParams({ from: from.toISOString(), to: to.toISOString(), granularity });
      setData(await api.get<Rollup>(`/api/v1/usage/rollups?${q}`));
    } catch (e) {
      setError(e);
    } finally {
      setLoading(false);
    }
  }, [api, range]);

  useEffect(() => {
    void load();
  }, [load]);

  const buckets = data ? byBucket(data.buckets) : [];
  const label = (iso: string) => (data?.granularity === 'DAY' ? iso.slice(5, 10) : iso.slice(11, 16));
  return (
    <section>
      <h2>Usage and cost</h2>
      <div className="toolbar">
        {(Object.keys(RANGES) as RangeKey[]).map((k) => (
          <button key={k} className={k === range ? 'active' : ''} onClick={() => setRange(k)}>{k}</button>
        ))}
        <button onClick={() => void load()} disabled={loading}>Refresh</button>
      </div>
      <ErrorBox error={error} />
      {data && (
        <>
          <div className="tiles">
            <div className="tile"><div className="muted">Calls</div><div className="big" data-testid="usage-calls">{int(data.calls)}</div></div>
            <div className="tile"><div className="muted">Cost (ledger)</div><div className="big" data-testid="usage-cost">{usd(data.actualCostUsd)}</div></div>
            <div className="tile"><div className="muted">Tokens</div><div className="big">{int(data.buckets.reduce((n, b) => n + b.inputTokens + b.outputTokens, 0))}</div></div>
            <div className="tile"><div className="muted">Source</div><div className="big">{data.source}</div></div>
          </div>
          <h3>Calls per {data.granularity.toLowerCase()}</h3>
          <BarChart testId="usage-chart" unit="calls" bars={buckets.map((b) => ({ label: label(b.start), value: b.calls }))} />
          <h3>Tokens per {data.granularity.toLowerCase()}</h3>
          <BarChart unit="tokens" bars={buckets.map((b) => ({ label: label(b.start), value: b.tokens }))} />
          <h3>By model and status</h3>
          <table>
            <thead><tr><th>Bucket (UTC)</th><th>Model</th><th>Status</th><th>Calls</th><th>In</th><th>Out</th><th>Cost</th><th>Estimated</th></tr></thead>
            <tbody>
              {data.buckets.map((b) => (
                <tr key={b.bucketStart + b.modelKey + b.status}>
                  <td>{b.bucketStart}</td><td>{b.modelKey || '—'}</td><td><span className={`status s-${b.status}`}>{b.status}</span></td>
                  <td>{int(b.calls)}</td><td>{int(b.inputTokens)}</td><td>{int(b.outputTokens)}</td><td>{usd(b.actualCostUsd)}</td><td>{int(b.estimatedCalls)}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <h3>Calls by status</h3>
          <ul className="inline">{byStatus(data.buckets).map(([s, n]) => <li key={s}><span className={`status s-${s}`}>{s}</span> {n}</li>)}</ul>
          <p className="muted">Cost is the ledger's figure; rows marked estimated used the gateway's estimate where the provider reported no usage.</p>
        </>
      )}
    </section>
  );
}
