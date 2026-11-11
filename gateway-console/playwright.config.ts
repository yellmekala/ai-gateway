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
  },
});
