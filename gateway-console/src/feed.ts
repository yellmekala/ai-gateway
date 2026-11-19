// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
// The live feed: a best-effort hint, reconciled against the ledger (plan 9.5).
//
// What the gateway promises about the feed is very little: no ordering, no replay, no memory of a disconnected client.
// So the console never treats the feed as the record. A hint only says "something happened"; the row shown is the
// ledger's. After any reconnect, and after any gap the console notices, it reads the ledger from the last time it is
// sure of, and the ledger's answer replaces whatever the feed said.

import type { Api, LedgerPage, LedgerRow } from './api';

export interface FeedHint {
  id: string;
  status: string;
  taskClass: string;
  modelKey: string | null;
  at: string;
}

export interface SseEvent {
  event: string;
  data: string;
}

/** Incremental SSE parser: feed it text chunks, get complete events back. Comments (keep-alives) are skipped. */
export class SseParser {
  private buffer = '';

  push(chunk: string): SseEvent[] {
    this.buffer += chunk.replace(/\r\n/g, '\n');
    const out: SseEvent[] = [];
    let idx: number;
    while ((idx = this.buffer.indexOf('\n\n')) >= 0) {
      const block = this.buffer.slice(0, idx);
      this.buffer = this.buffer.slice(idx + 2);
      let event = 'message';
      const data: string[] = [];
      for (const line of block.split('\n')) {
        if (line.startsWith(':')) continue;
        if (line.startsWith('event:')) event = line.slice(6).trim();
        else if (line.startsWith('data:')) data.push(line.slice(5).replace(/^ /, ''));
      }
      if (data.length > 0 || event !== 'message') out.push({ event, data: data.join('\n') });
    }
    return out;
  }
}

/**
 * The console's view of recent calls. Rows come from the ledger; hints from the feed sit in a separate list until
 * the ledger confirms them, and are labelled as unconfirmed in the UI.
 */
export class FeedState {
  /** Confirmed rows, newest first, keyed by id. */
  private rows = new Map<string, LedgerRow>();
  /** Feed hints not yet seen in a ledger read. */
  private hints = new Map<string, FeedHint>();
  /** The newest createdAt the console has from the ledger: the point a reconcile reads from. */
  private watermark: string | null = null;
  reconnects = 0;
  reconciled = 0;

  constructor(private readonly limit = 100) {}

  hint(h: FeedHint) {
    if (!this.rows.has(h.id)) this.hints.set(h.id, h);
  }

  /** Applies a ledger read. The ledger wins: a hinted id that the ledger returns becomes a confirmed row. */
  confirm(rows: LedgerRow[]) {
    for (const r of rows) {
      this.rows.set(r.id, r);
      this.hints.delete(r.id);
      if (this.watermark === null || r.createdAt > this.watermark) this.watermark = r.createdAt;
    }
    const sorted = [...this.rows.values()].sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1));
    this.rows = new Map(sorted.slice(0, this.limit).map((r) => [r.id, r]));
    this.reconciled += rows.length;
  }

  since(): string | null {
    return this.watermark;
  }

  confirmed(): LedgerRow[] {
    return [...this.rows.values()];
  }

  unconfirmed(): FeedHint[] {
    return [...this.hints.values()];
  }
}

/**
 * Reads every ledger row from {@code from} to now, following cursors, at most {@code maxPages} pages. The read starts
 * a little before the watermark because two rows can share a timestamp; duplicates are harmless (ids are keys).
 */
export async function readLedgerSince(api: Api, from: Date, now: Date = new Date(), maxPages = 10): Promise<LedgerRow[]> {
  const start = new Date(from.getTime() - 1000);
  const end = new Date(now.getTime() + 5000);
  const rows: LedgerRow[] = [];
  let cursor: string | null | undefined;
  for (let page = 0; page < maxPages; page++) {
    const q = new URLSearchParams({ from: start.toISOString(), to: end.toISOString(), limit: '200' });
    if (cursor) q.set('cursor', cursor);
    const res = await api.get<LedgerPage>(`/api/v1/invocations?${q}`);
    rows.push(...res.rows);
    cursor = res.nextCursor;
    if (!cursor) break;
  }
  return rows;
}
