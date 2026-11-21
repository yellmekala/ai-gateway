// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
// The console does not validate tokens: the gateway does, on every request. It reads the claims only to decide which
// screens to offer, and an offered screen still gets a 403 from the gateway if the roles are wrong. The token is held
// in memory for the tab's life and never written to storage, so closing the tab signs out.

export interface Session {
  token: string;
  tenantId: string;
  subject: string;
  roles: string[];
  expiresAt?: Date;
}

export const ROLE = {
  consumer: 'GATEWAY_CONSUMER',
  operator: 'GATEWAY_OPERATOR',
  promptOwner: 'PROMPT_OWNER',
  promptAdmin: 'PROMPT_ADMIN',
  auditor: 'SECURITY_AUDITOR',
  reviewer: 'RISK_REVIEWER',
} as const;

function base64UrlDecode(s: string): string {
  const padded = s.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((s.length + 3) % 4);
  const binary = atob(padded);
  const bytes = Uint8Array.from(binary, (c) => c.charCodeAt(0));
  return new TextDecoder().decode(bytes);
}

/** Reads a JWT's claims. Throws a plain message for anything that is not a three-part token with a tenant. */
export function readSession(raw: string, now: Date = new Date()): Session {
  const token = raw.trim().replace(/^Bearer\s+/i, '');
  const parts = token.split('.');
  if (parts.length !== 3) throw new Error('That is not a JWT (expected three dot-separated parts).');
  let claims: Record<string, unknown>;
  try {
    claims = JSON.parse(base64UrlDecode(parts[1])) as Record<string, unknown>;
  } catch {
    throw new Error('The token payload is not readable JSON.');
  }
  const tenantId = claims.tenant_id;
  if (typeof tenantId !== 'string' || tenantId.length === 0) throw new Error('The token has no tenant_id claim.');
  const roles = Array.isArray(claims.roles) ? claims.roles.filter((r): r is string => typeof r === 'string') : [];
  const expiresAt = typeof claims.exp === 'number' ? new Date(claims.exp * 1000) : undefined;
  if (expiresAt && expiresAt <= now) throw new Error('The token has expired. Mint a new one.');
  return { token, tenantId, subject: typeof claims.sub === 'string' ? claims.sub : '', roles, expiresAt };
}

export const has = (s: Session, ...roles: string[]) => roles.some((r) => s.roles.includes(r));
