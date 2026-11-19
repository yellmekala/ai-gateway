// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
// A plain SVG bar chart: one series, labelled axes, a value on hover. No chart library, so nothing to audit or update
// for one chart shape.

export interface Bar {
  label: string;
  value: number;
  title?: string;
}

export function BarChart({ bars, height = 160, unit, testId }: { bars: Bar[]; height?: number; unit: string; testId?: string }) {
  if (bars.length === 0) return <p className="muted" data-testid={testId}>No data in this range.</p>;
  const max = Math.max(1, ...bars.map((b) => b.value));
  const width = Math.max(320, bars.length * 28);
  const plot = height - 28;
  const bw = Math.min(40, Math.max(6, Math.floor(width / bars.length) - 6));
  return (
    <svg role="img" aria-label={`${unit} per bucket`} width={width} height={height} data-testid={testId} className="chart">
      <line x1={0} y1={plot} x2={width} y2={plot} className="axis" />
      <text x={2} y={12} className="tick">{max.toLocaleString('en-US')} {unit}</text>
      {bars.map((b, i) => {
        const h = Math.round((b.value / max) * (plot - 18));
        const x = i * (bw + 6) + 3;
        return (
          <g key={b.label + i}>
            <rect x={x} y={plot - h} width={bw} height={h} className="bar" data-value={b.value}>
              <title>{b.title ?? `${b.label}: ${b.value} ${unit}`}</title>
            </rect>
            {(bars.length <= 12 || i % Math.ceil(bars.length / 12) === 0) && (
              <text x={x} y={height - 8} className="tick">{b.label}</text>
            )}
          </g>
        );
      })}
    </svg>
  );
}
