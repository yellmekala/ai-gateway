// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { describe, expect, it } from 'vitest';
import { tabsFor } from './App';
import { Api, ApiError, toApiError } from './api';
import { readSession } from './auth';
import { byBucket, usd } from './format';

const jwt = (claims: object) =>
  ['e30', Buffer.from(JSON.stringify(claims)).toString('base64url'), 'sig'].join('.');

describe('error handling (plan 9.1)', () => {
  it('keeps the gateway code, message, correlation id and Retry-After', async () => {
    const res = new Response(JSON.stringify({ code: 'BUDGET_BLOCKED', message: 'Budget exhausted', correlationId: 'c-1' }),
      { status: 429, headers: { 'Retry-After': '30' } });
    const e = await toApiError(res);
    expect(e).toBeInstanceOf(ApiError);
    expect([e.status, e.code, e.message, e.correlationId, e.retryAfterSeconds]).toEqual([429, 'BUDGET_BLOCKED', 'Budget exhausted', 'c-1', 30]);
    expect(e.advice).toBe('Try again in 30s.');
  });

  it('a non-JSON error body still becomes a typed error', async () => {
    const e = await toApiError(new Response('<html>bad gateway</html>', { status: 502, statusText: 'Bad Gateway' }));
    expect(e.code).toBe('HTTP_502');
    expect(e.message).toBe('Bad Gateway');
  });

  it('sends the bearer token, and a 403 is surfaced, never retried', async () => {
    const calls: RequestInit[] = [];
    const fake = (async (_u: string, init: RequestInit) => {
      calls.push(init);
      return new Response(JSON.stringify({ code: 'FORBIDDEN', message: 'no' }), { status: 403 });
    }) as unknown as typeof fetch;
    await expect(new Api('tok', 'http://gw', fake).request('PUT', '/x', { a: 1 })).rejects.toMatchObject({ status: 403 });
    expect(calls).toHaveLength(1);
    expect((calls[0].headers as Record<string, string>).Authorization).toBe('Bearer tok');
  });
});

describe('session and screens', () => {
  it('reads tenant, subject and roles; refuses tokens without a tenant or already expired', () => {
    const s = readSession('Bearer ' + jwt({ sub: 'op-1', tenant_id: 't-1', roles: ['GATEWAY_OPERATOR'], exp: 4102444800 }));
    expect([s.tenantId, s.subject, s.roles]).toEqual(['t-1', 'op-1', ['GATEWAY_OPERATOR']]);
    expect(() => readSession(jwt({ sub: 'x' }))).toThrow(/tenant_id/);
    expect(() => readSession(jwt({ tenant_id: 't', exp: 1 }))).toThrow(/expired/);
    expect(() => readSession('not-a-token')).toThrow(/three/);
  });

  it('offers screens by role; the gateway still decides', () => {
    const base = { token: 't', tenantId: 't', subject: 's' };
    expect(tabsFor({ ...base, roles: ['GATEWAY_CONSUMER'] })).toEqual(['usage', 'ledger', 'live']);
    expect(tabsFor({ ...base, roles: ['GATEWAY_OPERATOR'] })).toEqual(['usage', 'ledger', 'live', 'budgets']);
    expect(tabsFor({ ...base, roles: ['PROMPT_OWNER'] })).toEqual(['prompts']);
    expect(tabsFor({ ...base, roles: [] })).toEqual([]);
  });
});

describe('formatting', () => {
  it('shows money as the gateway sent it and does not add it up', () => {
    expect(usd('0.00003810')).toBe('$0.00003810');
    expect(usd(0.0000381)).toBe('$0.00003810');
    expect(usd(null)).toBe('—');
  });

  it('groups buckets by time, summing integer counts only', () => {
    const g = byBucket([
      { bucketStart: '2026-11-10T01:00:00Z', calls: 1, inputTokens: 5, outputTokens: 2 },
      { bucketStart: '2026-11-10T00:00:00Z', calls: 2, inputTokens: 1, outputTokens: 1 },
      { bucketStart: '2026-11-10T01:00:00Z', calls: 3, inputTokens: 0, outputTokens: 0 },
    ]);
    expect(g).toEqual([
      { start: '2026-11-10T00:00:00Z', calls: 2, tokens: 2 },
      { start: '2026-11-10T01:00:00Z', calls: 4, tokens: 7 },
    ]);
  });
});

import { resolveGatewayUrl } from './api';
describe('resolveGatewayUrl', () => {
  it('same origin when the gateway served a runtime config', () => {
    expect(resolveGatewayUrl({ oidcIssuer: 'https://a/realms/p' }, {}, 'https://gateway.example')).toBe('https://gateway.example');
  });
  it('explicit apiBase wins; dev default stays localhost:8080', () => {
    expect(resolveGatewayUrl({ apiBase: 'https://api.example/' }, {}, 'https://x')).toBe('https://api.example');
    expect(resolveGatewayUrl({}, {}, 'http://localhost:5173')).toBe('http://localhost:8080');
  });
});
