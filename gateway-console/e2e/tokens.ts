// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { createSign } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

// Mints short-lived RS256 tokens for the e2e run with the local development key (git-ignored, never committed),
// matching scripts/dev-token.sh: the gateway must be started with the matching public key and issuer.
const KEY_PATH = process.env.E2E_JWT_KEY ?? resolve(dirname(fileURLToPath(import.meta.url)), '../../private/dev-jwt/private.pem');
const ISSUER = process.env.E2E_JWT_ISSUER ?? 'https://issuer.local.example';

const b64 = (o: object) => Buffer.from(JSON.stringify(o)).toString('base64url');

export function token(tenant: string, roles: string[], subject: string): string {
  const now = Math.floor(Date.now() / 1000);
  const head = b64({ alg: 'RS256', typ: 'JWT' });
  const body = b64({ iss: ISSUER, aud: ['ai-gateway'], sub: subject, tenant_id: tenant, roles, iat: now, exp: now + 1800 });
  const sig = createSign('RSA-SHA256').update(`${head}.${body}`).sign(readFileSync(KEY_PATH)).toString('base64url');
  return `${head}.${body}.${sig}`;
}
