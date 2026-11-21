// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { defineConfig } from '@playwright/test';

// The golden path runs against a real gateway (E2E_GATEWAY_URL, default http://localhost:8080) started separately,
// with Postgres and Redis behind it and this origin in GATEWAY_CONSOLE_ORIGINS. Playwright starts only the console.
export default defineConfig({
  testDir: 'e2e',
  timeout: 120_000,
  expect: { timeout: 15_000 },
  workers: 1,
  reporter: [['list']],
  use: {
    baseURL: 'http://localhost:5173',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  webServer: {
    command: 'npx vite --port 5173 --strictPort',
    url: 'http://localhost:5173',
    reuseExistingServer: true,
    timeout: 60_000,
    // D1.2.3: SSO is switched on for the e2e run. The issuer is a host that never resolves; oidc-login.spec.ts serves
    // it from Playwright's router. Set VITE_OIDC_ISSUER to point a local run at a real provider instead.
    env: {
      VITE_OIDC_ISSUER: process.env.VITE_OIDC_ISSUER ?? 'http://idp.e2e.invalid/realms/platform',
      VITE_OIDC_CLIENT_ID: process.env.VITE_OIDC_CLIENT_ID ?? 'gateway-console',
      ...(process.env.VITE_GATEWAY_URL ? { VITE_GATEWAY_URL: process.env.VITE_GATEWAY_URL } : {}),
    },
  },
});
