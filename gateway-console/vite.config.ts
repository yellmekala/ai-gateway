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
