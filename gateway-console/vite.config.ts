// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

// The console talks to the gateway cross-origin (the gateway's CORS list names this origin), with a bearer token.
// No dev proxy: the browser path is the one a deployment uses, so CORS is exercised, not bypassed.
export default defineConfig({
  plugins: [react()],
  server: { port: 5173, strictPort: true },
  preview: { port: 5173, strictPort: true },
  test: { environment: 'node', include: ['src/**/*.test.ts'] },
});
