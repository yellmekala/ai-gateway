// Screenshots for docs/evidence/phase10/, taken from the running demonstration stack after demo/run_faults.sh.
// Uses the console's Playwright install:  node demo/capture_evidence.mjs [traceId]
// The trace id is a call's id in Jaeger (find one in docs/evidence/phase10/collector/traces.jsonl by its
// gateway.correlation_id). Grafana allows anonymous Viewer access in the demo stack only; nothing here signs in.
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';

const require = createRequire(new URL('../gateway-console/package.json', import.meta.url));
const { chromium } = require('playwright');

const out = 'docs/evidence/phase10';
mkdirSync(out, { recursive: true });
const traceId = process.argv[2];

const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1600, height: 1000 } });

async function shot(name, url, { waitFor, wait = 2500, fullPage = false, height } = {}) {
  if (height) await page.setViewportSize({ width: 1600, height });
  await page.goto(url, { waitUntil: 'load' });
  if (waitFor) await page.locator(waitFor).first().waitFor({ timeout: 30000 });
  await page.waitForTimeout(wait);
  await page.screenshot({ path: `${out}/${name}.png`, fullPage });
  console.log(`${out}/${name}.png`);
  await page.setViewportSize({ width: 1600, height: 1000 });
}

// 1. The dashboard over the fault run. Grafana renders panels lazily inside its own scroll container, so the
//    viewport is made tall enough to hold the whole dashboard instead of using a full-page screenshot.
await shot('01-grafana-dashboard', 'http://localhost:3000/d/ai-gateway/ai-gateway?orgId=1&from=now-30m&to=now',
  { waitFor: '[data-testid="data-testid panel content"], .react-grid-item', wait: 10000, height: 2600 });

// 2. Prometheus: the alert rules and their state.
await shot('02-prometheus-alerts', 'http://localhost:9090/alerts', { wait: 4000, fullPage: true });

// 3. Mailpit: one mail per rule, routed to the owning team.
await shot('03-mailpit-inbox', 'http://localhost:8025/', { wait: 3000 });

// 4. Jaeger: one call's trace (retry then failover when the id is such a call).
if (traceId) {
  await shot('04-jaeger-trace', `http://localhost:16686/trace/${traceId}`, { wait: 4000, fullPage: true });
}

await browser.close();
