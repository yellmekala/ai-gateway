// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
// Display helpers. Money arrives from the gateway as a decimal; the console shows it and never does arithmetic on it,
// because a browser number is a binary float. Every total on screen is a total the gateway computed.

export function usd(v: number | string | null | undefined): string {
  if (v === null || v === undefined || v === '') return '—';
  const s = typeof v === 'number' ? v.toFixed(8) : v;
  return `$${s}`;
}

export function int(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : v.toLocaleString('en-US');
}

export function shortId(id: string): string {
  return id.slice(0, 8);
}

export function time(iso: string): string {
  return iso.replace('T', ' ').replace(/\.\d+Z$/, 'Z');
}

/** Groups rollup buckets by start time and sums calls and tokens (integers, safe to add). Cost is not summed here. */
export function byBucket(buckets: { bucketStart: string; calls: number; inputTokens: number; outputTokens: number }[]) {
  const map = new Map<string, { start: string; calls: number; tokens: number }>();
  for (const b of buckets) {
    const e = map.get(b.bucketStart) ?? { start: b.bucketStart, calls: 0, tokens: 0 };
    e.calls += b.calls;
    e.tokens += b.inputTokens + b.outputTokens;
    map.set(b.bucketStart, e);
  }
  return [...map.values()].sort((a, b) => (a.start < b.start ? -1 : 1));
}

/** Calls per status across buckets, for the status breakdown. */
export function byStatus(buckets: { status: string; calls: number }[]) {
  const map = new Map<string, number>();
  for (const b of buckets) map.set(b.status, (map.get(b.status) ?? 0) + b.calls);
  return [...map.entries()].sort((a, b) => b[1] - a[1]);
}
