import { defineConfig } from '@playwright/test';
import base from './playwright.config';

// Screenshots for docs/evidence/phase9 (the manual walkthrough of plan 9.1 and 9.2). Not part of `npm run e2e`.
export default defineConfig({ ...base, testDir: 'capture', use: { ...base.use, viewport: { width: 1280, height: 860 } } });
