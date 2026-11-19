// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { describe, expect, it } from 'vitest';
import { Api, type LedgerRow } from './api';
import { FeedState, readLedgerSince, SseParser } from './feed';

const row = (id: string, createdAt: string, status = 'OK'): LedgerRow => ({
  id, correlationId: id, taskClass: 'SUMMARY', status, executionCertainty: 'EXECUTED', fallback: false,
  gatewayLatencyMs: 1, createdAt,
});

describe('SseParser', () => {
  it('parses events split across chunks and skips keep-alive comments', () => {
    const p = new SseParser();
    expect(p.push('event: hello\ndata: {"live":true}\n')).toEqual([]);
    expect(p.push('\n:keep-alive\n\nevent: call\r\ndata: {"id":"a"}\r\n\r\n')).toEqual([
      { event: 'hello', data: '{"live":true}' },
      { event: 'call', data: '{"id":"a"}' },
    ]);
  });
});

describe('FeedState (plan 9.5: the ledger is authoritative)', () => {
  it('a hint stays unconfirmed until a ledger read returns its row', () => {
    const s = new FeedState();
    s.hint({ id: 'a', status: 'OK', taskClass: 'SUMMARY', modelKey: null, at: '2026-11-10T00:00:01Z' });
    expect(s.unconfirmed().map((h) => h.id)).toEqual(['a']);
    expect(s.confirmed()).toEqual([]);
    s.confirm([row('a', '2026-11-10T00:00:01Z')]);
    expect(s.unconfirmed()).toEqual([]);
    expect(s.confirmed().map((r) => r.id)).toEqual(['a']);
  });

  it('the ledger status wins over the hint, and rows missed while disconnected appear after reconcile', () => {
    const s = new FeedState();
    s.confirm([row('a', '2026-11-10T00:00:01Z')]);
    // Disconnected: b and c happened, no hints arrived. Then a reconcile reads from the watermark.
    expect(s.since()).toBe('2026-11-10T00:00:01Z');
    s.hint({ id: 'd', status: 'OK', taskClass: 'SUMMARY', modelKey: null, at: '2026-11-10T00:00:04Z' });
    s.confirm([row('b', '2026-11-10T00:00:02Z'), row('c', '2026-11-10T00:00:03Z', 'UNKNOWN_OUTCOME'),
      row('d', '2026-11-10T00:00:04Z', 'PARTIAL_STREAM')]);
    expect(s.confirmed().map((r) => r.id)).toEqual(['d', 'c', 'b', 'a']);
    expect(s.confirmed()[0].status).toBe('PARTIAL_STREAM');
    expect(s.since()).toBe('2026-11-10T00:00:04Z');
  });

  it('a duplicate ledger row (overlapping reads) is kept once, and the list is bounded', () => {
    const s = new FeedState(2);
    s.confirm([row('a', '2026-11-10T00:00:01Z'), row('b', '2026-11-10T00:00:02Z')]);
    s.confirm([row('b', '2026-11-10T00:00:02Z'), row('c', '2026-11-10T00:00:03Z')]);
    expect(s.confirmed().map((r) => r.id)).toEqual(['c', 'b']);
  });
});

describe('readLedgerSince', () => {
  it('follows cursors, starts a second before the watermark, and stops at the last page', async () => {
    const urls: string[] = [];
    const pages = [
      { rows: [row('a', '2026-11-10T00:00:02Z')], nextCursor: 'k1' },
      { rows: [row('b', '2026-11-10T00:00:01Z')], nextCursor: null },
    ];
    const fake = (async (url: string) => {
      urls.push(url);
      return new Response(JSON.stringify(pages.shift()), { status: 200 });
    }) as typeof fetch;
    const api = new Api('t', 'http://gw', fake);
    const rows = await readLedgerSince(api, new Date('2026-11-10T00:00:10Z'), new Date('2026-11-10T00:01:00Z'));
    expect(rows.map((r) => r.id)).toEqual(['a', 'b']);
    expect(urls).toHaveLength(2);
    expect(decodeURIComponent(urls[0])).toContain('from=2026-11-10T00:00:09.000Z');
    expect(urls[1]).toContain('cursor=k1');
  });
});
