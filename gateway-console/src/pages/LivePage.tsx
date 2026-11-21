// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { useEffect, useRef, useState } from 'react';
import { ApiError, type Api } from '../api';
import { ErrorBox } from '../ErrorBox';
import { FeedState, readLedgerSince, SseParser, type FeedHint } from '../feed';
import { shortId, time } from '../format';

type Conn = 'connecting' | 'live' | 'degraded' | 'disconnected';

/**
 * Plan 9.5: recent calls, nudged by the live feed and confirmed by the ledger. A hint shows as "unconfirmed" until a
 * ledger read returns that row; after every (re)connect the console reads the ledger from its watermark, so whatever
 * the feed lost while away is filled in from the record. The Disconnect button exists to demonstrate exactly that.
 */
export function LivePage({ api }: { api: Api }) {
  const state = useRef(new FeedState());
  const [, setTick] = useState(0);
  const [conn, setConn] = useState<Conn>('connecting');
  const [paused, setPaused] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [lastReconcile, setLastReconcile] = useState<string>('');
  // Bumped to retry the connection: after the server closes it (maximum life) or refuses it (Retry-After).
  const [attempt, setAttempt] = useState(0);
  const rerender = () => setTick((n) => n + 1);

  const reconcile = async (why: string) => {
    const since = state.current.since();
    const from = since ? new Date(since) : new Date(Date.now() - 15 * 60_000);
    const rows = await readLedgerSince(api, from);
    state.current.confirm(rows);
    setLastReconcile(`${why}: ${rows.length} row(s) read from the ledger since ${from.toISOString()}`);
    rerender();
  };

  useEffect(() => {
    if (paused) {
      setConn('disconnected');
      return;
    }
    const abort = new AbortController();
    let pending: ReturnType<typeof setTimeout> | undefined;
    let retry: ReturnType<typeof setTimeout> | undefined;
    const retryIn = (seconds: number) => {
      if (!abort.signal.aborted) retry = setTimeout(() => setAttempt((n) => n + 1), seconds * 1000);
    };
    (async () => {
      try {
        setConn('connecting');
        setError(null);
        const res = await api.stream('/api/v1/feed', abort.signal);
        const reader = res.body!.pipeThrough(new TextDecoderStream()).getReader();
        const parser = new SseParser();
        state.current.reconnects++;
        await reconcile(state.current.reconnects === 1 ? 'initial load' : 'reconnected');
        for (;;) {
          const { value, done } = await reader.read();
          if (done) break;
          for (const ev of parser.push(value)) {
            if (ev.event === 'hello') {
              setConn((JSON.parse(ev.data) as { live: boolean }).live ? 'live' : 'degraded');
            } else if (ev.event === 'call') {
              state.current.hint(JSON.parse(ev.data) as FeedHint);
              rerender();
              // Confirm from the ledger shortly after a hint, batching bursts into one read.
              clearTimeout(pending);
              pending = setTimeout(() => void reconcile('hint').catch(setError), 400);
            }
          }
        }
        setConn('disconnected');
        retryIn(1);
      } catch (e) {
        if (!abort.signal.aborted) {
          setError(e);
          setConn('disconnected');
          // A refusal of identity or role is final; an overload or a network failure is retried.
          if (!(e instanceof ApiError)) retryIn(5);
          else if (e.status === 429 || e.status === 503) retryIn(e.retryAfterSeconds ?? 5);
        }
      }
    })();
    return () => {
      clearTimeout(pending);
      clearTimeout(retry);
      abort.abort();
    };
  }, [api, paused, attempt]);

  const hints = state.current.unconfirmed();
  const rows = state.current.confirmed();
  return (
    <section>
      <h2>Live calls</h2>
      <div className="toolbar">
        <span className={`conn c-${conn}`} data-testid="feed-state">{conn}</span>
        <button onClick={() => setPaused((p) => !p)} data-testid="feed-toggle">{paused ? 'Reconnect' : 'Disconnect'}</button>
        <button onClick={() => void reconcile('manual').catch(setError)}>Reconcile now</button>
        <span className="muted" data-testid="feed-reconcile">{lastReconcile}</span>
      </div>
      <p className="muted">The feed is a best-effort hint. Rows below are the ledger's; hints wait in "unconfirmed" until the ledger returns them.</p>
      <ErrorBox error={error} />
      {hints.length > 0 && (
        <>
          <h3>Unconfirmed hints</h3>
          <ul className="inline">{hints.map((h) => <li key={h.id}>{shortId(h.id)} <span className={`status s-${h.status}`}>{h.status}</span></li>)}</ul>
        </>
      )}
      <table data-testid="live-table">
        <thead><tr><th>Time (UTC)</th><th>Id</th><th>Status</th><th>Model</th><th>Certainty</th></tr></thead>
        <tbody>{rows.map((r) => (
          <tr key={r.id} data-id={r.id}><td>{time(r.createdAt)}</td><td title={r.id}>{shortId(r.id)}</td>
            <td><span className={`status s-${r.status}`}>{r.status}</span></td><td>{r.modelKey ?? '—'}</td><td>{r.executionCertainty}</td></tr>
        ))}</tbody>
      </table>
    </section>
  );
}
