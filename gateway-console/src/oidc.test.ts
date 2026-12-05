// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { describe, expect, it } from 'vitest';
import { authorizeUrl, beginLogin, completeLogin, oidcConfigFromEnv, parseCallback, pkceChallenge } from './oidc';

class MemoryStorage {
  private m = new Map<string, string>();
  get length() { return this.m.size; }
  clear() { this.m.clear(); }
  getItem(k: string) { return this.m.get(k) ?? null; }
  key(i: number) { return [...this.m.keys()][i] ?? null; }
  removeItem(k: string) { this.m.delete(k); }
  setItem(k: string, v: string) { this.m.set(k, v); }
}

const CFG = { issuer: 'https://idp.example/realms/platform', clientId: 'gateway-console', redirectUri: 'http://localhost:5173/', scope: 'openid' };
const DISCOVERY = { authorization_endpoint: `${CFG.issuer}/auth`, token_endpoint: `${CFG.issuer}/token` };

describe('OIDC sign-in (D1.2.3)', () => {
  it('computes the RFC 7636 S256 challenge (appendix B example)', async () => {
    expect(await pkceChallenge('dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk')).toBe('E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM');
  });

  it('is off unless both issuer and client id are configured', () => {
    expect(oidcConfigFromEnv({}, 'http://localhost:5173')).toBeNull();
    expect(oidcConfigFromEnv({ VITE_OIDC_ISSUER: CFG.issuer }, 'http://localhost:5173')).toBeNull();
    expect(oidcConfigFromEnv({ VITE_OIDC_ISSUER: `${CFG.issuer}/`, VITE_OIDC_CLIENT_ID: 'c' }, 'http://localhost:5173'))
      .toEqual({ issuer: CFG.issuer, clientId: 'c', redirectUri: 'http://localhost:5173/', scope: 'openid' });
  });

  it('builds a code + PKCE request and keeps the verifier for the return trip only', async () => {
    const storage = new MemoryStorage() as unknown as Storage;
    const fetchImpl = (async () => new Response(JSON.stringify(DISCOVERY))) as typeof fetch;
    const url = new URL(await beginLogin(CFG, storage, fetchImpl));
    expect(url.origin + url.pathname).toBe(DISCOVERY.authorization_endpoint);
    expect(url.searchParams.get('response_type')).toBe('code');
    expect(url.searchParams.get('code_challenge_method')).toBe('S256');
    const pending = JSON.parse(storage.getItem('gateway-console.oidc.pending')!);
    expect(url.searchParams.get('state')).toBe(pending.state);
    expect(url.searchParams.get('code_challenge')).toBe(await pkceChallenge(pending.verifier));
    expect(url.toString()).not.toContain(pending.verifier);
  });

  it('exchanges the code with the verifier, once, and refuses a state mismatch', async () => {
    const storage = new MemoryStorage() as unknown as Storage;
    storage.setItem('gateway-console.oidc.pending', JSON.stringify({ verifier: 'v'.repeat(43), state: 's1', tokenEndpoint: DISCOVERY.token_endpoint }));
    let sent = '';
    const fetchImpl = (async (_: unknown, init?: RequestInit) => {
      sent = String(init?.body);
      return new Response(JSON.stringify({ access_token: 'a.b.c' }));
    }) as typeof fetch;
    expect(await completeLogin(CFG, { code: 'c1', state: 's1' }, storage, fetchImpl)).toBe('a.b.c');
    const form = new URLSearchParams(sent);
    expect(form.get('code_verifier')).toBe('v'.repeat(43));
    expect(form.get('grant_type')).toBe('authorization_code');
    await expect(completeLogin(CFG, { code: 'c1', state: 's1' }, storage, fetchImpl)).rejects.toThrow('No sign-in');

    storage.setItem('gateway-console.oidc.pending', JSON.stringify({ verifier: 'v', state: 's1', tokenEndpoint: 'x' }));
    await expect(completeLogin(CFG, { code: 'c1', state: 'forged' }, storage, fetchImpl)).rejects.toThrow('state mismatch');
  });

  it('recognises a callback, a provider error, and an ordinary page load', () => {
    expect(parseCallback('http://localhost:5173/?code=c&state=s')).toEqual({ code: 'c', state: 's' });
    expect(parseCallback('http://localhost:5173/?error=access_denied')).toEqual({ error: 'access_denied' });
    expect(parseCallback('http://localhost:5173/')).toBeNull();
  });

  it('puts every parameter in the authorize URL', () => {
    const u = new URL(authorizeUrl(DISCOVERY.authorization_endpoint, CFG, 'st', 'ch'));
    expect(Object.fromEntries(u.searchParams)).toEqual({
      response_type: 'code', client_id: 'gateway-console', redirect_uri: 'http://localhost:5173/', scope: 'openid',
      state: 'st', code_challenge: 'ch', code_challenge_method: 'S256',
    });
  });
});

describe('runtime config', () => {
  it('runtime issuer and client win over the Vite env, and redirect defaults to the origin', () => {
    const cfg = oidcConfigFromEnv({ VITE_OIDC_ISSUER: 'http://localhost:8081/realms/x', VITE_OIDC_CLIENT_ID: 'dev' }, 'https://gw.example',
      { oidcIssuer: 'https://auth.example/realms/platform/', oidcClientId: 'gateway-console' });
    expect(cfg).toEqual({ issuer: 'https://auth.example/realms/platform', clientId: 'gateway-console', redirectUri: 'https://gw.example/', scope: 'openid' });
  });
  it('an empty runtime config falls back to the env', () => {
    expect(oidcConfigFromEnv({ VITE_OIDC_ISSUER: 'http://i', VITE_OIDC_CLIENT_ID: 'c' }, 'http://localhost:5173', {})?.clientId).toBe('c');
  });
});
