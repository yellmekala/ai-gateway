// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
// D1.2.3: sign-in through the identity provider (OIDC authorization code with PKCE, public client, no secret).
// It sits beside the paste-a-token sign-in, which stays for local development and CI.
//
// What is stored where:
//   - the PKCE verifier and the state value: sessionStorage, for the length of one redirect, then removed. Neither is
//     a credential on its own (the verifier is useless without the one-time code, and the code is single-use).
//   - the access token: memory only, like a pasted token. Closing the tab signs out.
// The console still validates nothing: the gateway checks issuer, audience, signature, expiry and roles on every call.

export interface OidcConfig {
  issuer: string;
  clientId: string;
  redirectUri: string;
  scope: string;
}

interface Discovery {
  authorization_endpoint: string;
  token_endpoint: string;
}

const PENDING_KEY = 'gateway-console.oidc.pending';

/** Read from Vite env. Absent issuer or client means no SSO button: the paste sign-in is the only way in. */
export function oidcConfigFromEnv(
  env: Record<string, unknown> = import.meta.env ?? {},
  origin = globalThis.location?.origin,
  runtime: { oidcIssuer?: string; oidcClientId?: string } = (globalThis as { __CONSOLE_CONFIG__?: { oidcIssuer?: string; oidcClientId?: string } }).__CONSOLE_CONFIG__ ?? {},
): OidcConfig | null {
  // Runtime config (served by the gateway) wins over the build-time Vite env, so one build serves every environment.
  const issuer = runtime.oidcIssuer || env.VITE_OIDC_ISSUER;
  const clientId = runtime.oidcClientId || env.VITE_OIDC_CLIENT_ID;
  if (typeof issuer !== 'string' || !issuer || typeof clientId !== 'string' || !clientId) return null;
  return {
    issuer: issuer.replace(/\/$/, ''),
    clientId,
    redirectUri: typeof env.VITE_OIDC_REDIRECT_URI === 'string' && env.VITE_OIDC_REDIRECT_URI ? env.VITE_OIDC_REDIRECT_URI : `${origin}/`,
    scope: typeof env.VITE_OIDC_SCOPE === 'string' && env.VITE_OIDC_SCOPE ? env.VITE_OIDC_SCOPE : 'openid',
  };
}

const b64url = (bytes: Uint8Array) =>
  btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');

/** 32 random bytes, base64url: 43 characters, inside RFC 7636's 43 to 128. */
export function randomToken(): string {
  return b64url(crypto.getRandomValues(new Uint8Array(32)));
}

/** RFC 7636 S256: base64url(SHA-256(verifier)). */
export async function pkceChallenge(verifier: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier));
  return b64url(new Uint8Array(digest));
}

export async function discover(cfg: OidcConfig, fetchImpl: typeof fetch = fetch): Promise<Discovery> {
  const res = await fetchImpl(`${cfg.issuer}/.well-known/openid-configuration`);
  if (!res.ok) throw new Error(`The identity provider did not answer (HTTP ${res.status}).`);
  const d = (await res.json()) as Partial<Discovery>;
  if (!d.authorization_endpoint || !d.token_endpoint) throw new Error('The identity provider metadata is incomplete.');
  return { authorization_endpoint: d.authorization_endpoint, token_endpoint: d.token_endpoint };
}

export function authorizeUrl(endpoint: string, cfg: OidcConfig, state: string, challenge: string): string {
  const u = new URL(endpoint);
  u.searchParams.set('response_type', 'code');
  u.searchParams.set('client_id', cfg.clientId);
  u.searchParams.set('redirect_uri', cfg.redirectUri);
  u.searchParams.set('scope', cfg.scope);
  u.searchParams.set('state', state);
  u.searchParams.set('code_challenge', challenge);
  u.searchParams.set('code_challenge_method', 'S256');
  return u.toString();
}

/** Builds the redirect and remembers the verifier and state for the return trip. The caller navigates. */
export async function beginLogin(cfg: OidcConfig, storage: Storage = sessionStorage, fetchImpl: typeof fetch = fetch): Promise<string> {
  const d = await discover(cfg, fetchImpl);
  const verifier = randomToken();
  const state = randomToken();
  storage.setItem(PENDING_KEY, JSON.stringify({ verifier, state, tokenEndpoint: d.token_endpoint }));
  return authorizeUrl(d.authorization_endpoint, cfg, state, await pkceChallenge(verifier));
}

/** {code, state} when this page load is the return from the provider, an error message if the provider refused, or null. */
export function parseCallback(href: string): { code: string; state: string } | { error: string } | null {
  const u = new URL(href);
  const error = u.searchParams.get('error');
  if (error) return { error: u.searchParams.get('error_description') ?? error };
  const code = u.searchParams.get('code');
  const state = u.searchParams.get('state');
  return code && state ? { code, state } : null;
}

/**
 * Exchanges the code for an access token. Refuses a state that does not match (a forged or replayed redirect) and a
 * missing pending login. The pending entry is removed first, so a code can be tried once.
 */
export async function completeLogin(
  cfg: OidcConfig,
  callback: { code: string; state: string },
  storage: Storage = sessionStorage,
  fetchImpl: typeof fetch = fetch,
): Promise<string> {
  const raw = storage.getItem(PENDING_KEY);
  storage.removeItem(PENDING_KEY);
  if (!raw) throw new Error('No sign-in was started from this tab. Start again.');
  const pending = JSON.parse(raw) as { verifier: string; state: string; tokenEndpoint: string };
  if (pending.state !== callback.state) throw new Error('The sign-in response does not match this tab (state mismatch).');
  const res = await fetchImpl(pending.tokenEndpoint, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({
      grant_type: 'authorization_code',
      code: callback.code,
      redirect_uri: cfg.redirectUri,
      client_id: cfg.clientId,
      code_verifier: pending.verifier,
    }).toString(),
  });
  if (!res.ok) throw new Error(`The identity provider refused the sign-in (HTTP ${res.status}).`);
  const body = (await res.json()) as { access_token?: unknown };
  if (typeof body.access_token !== 'string') throw new Error('The identity provider returned no access token.');
  return body.access_token;
}
