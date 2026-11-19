// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { expect, test } from '@playwright/test';
import { token } from '../e2e/tokens';

// Run after the golden path, with E2E_TENANT set to the tenant it used, to photograph each screen with real data.
const TENANT = process.env.E2E_TENANT!;
const OUT = '../docs/evidence/phase9';
const ADMIN = token(TENANT, ['GATEWAY_OPERATOR', 'PROMPT_ADMIN'], 'console-admin');

test('walkthrough screenshots', async ({ page }) => {
  await page.goto('/');
  await page.screenshot({ path: `${OUT}/01-sign-in.png` });

  // A token with a broken signature: the gateway refuses it and the console shows the typed error.
  const forged = ADMIN.slice(0, -6) + 'AAAAAA';
  await page.getByTestId('token').fill(forged);
  await page.getByTestId('signin').click();
  await expect(page.getByTestId('error')).toContainText('401');
  await page.screenshot({ path: `${OUT}/02-rejected-token.png` });
  await page.getByRole('button', { name: 'Sign out' }).click();

  await page.getByTestId('token').fill(ADMIN);
  await page.getByTestId('signin').click();
  await expect(page.getByTestId('usage-chart')).toBeVisible();
  await page.screenshot({ path: `${OUT}/03-usage.png`, fullPage: true });

  await page.getByTestId('tab-ledger').click();
  await expect(page.getByTestId('ledger-table')).toContainText('RISK_BLOCKED');
  await page.screenshot({ path: `${OUT}/04-ledger.png`, fullPage: true });
  await page.getByTestId('group-Blocked').click();
  await expect(page.getByTestId('ledger-table').locator('tbody tr')).toHaveCount(1);
  await page.getByTestId('ledger-table').locator('tbody tr').first().click();
  await expect(page.getByTestId('ledger-detail')).toBeVisible();
  await page.screenshot({ path: `${OUT}/05-ledger-blocked-detail.png`, fullPage: true });

  await page.getByTestId('tab-budgets').click();
  await page.getByTestId('budget-load').click();
  await expect(page.getByTestId('budget-available')).toBeVisible();
  await page.screenshot({ path: `${OUT}/06-budget.png`, fullPage: true });

  await page.getByTestId('tab-prompts').click();
  await page.getByRole('button', { name: 'account-summary' }).click();
  await expect(page.getByTestId('prompt-versions')).toContainText('ACTIVE');
  await page.screenshot({ path: `${OUT}/07-prompts.png`, fullPage: true });

  await page.getByTestId('tab-live').click();
  await expect(page.getByTestId('feed-state')).toHaveText('live');
  await expect(page.getByTestId('feed-reconcile')).toContainText('initial load');
  await page.screenshot({ path: `${OUT}/08-live.png`, fullPage: true });
});

test('live feed reconnect screenshots', async ({ page, request }) => {
  const consumer = token(TENANT, ['GATEWAY_CONSUMER'], 'app-1');
  await page.goto('/');
  await page.getByTestId('token').fill(ADMIN);
  await page.getByTestId('signin').click();
  await page.getByTestId('tab-live').click();
  await expect(page.getByTestId('feed-state')).toHaveText('live');
  await page.getByTestId('feed-toggle').click();
  await expect(page.getByTestId('feed-state')).toHaveText('disconnected');
  const r = await request.post(`${process.env.E2E_GATEWAY_URL ?? 'http://localhost:8080'}/api/v1/chat`, {
    headers: { Authorization: `Bearer ${consumer}`, 'Idempotency-Key': `cap-${crypto.randomUUID()}` },
    data: { taskClass: 'SUMMARY', messages: [{ role: 'USER', content: 'Reply with the word four.' }], settings: { temperature: 0, maxOutputTokens: 10 } },
  });
  expect(r.status()).toBe(200);
  const id = (await r.json()).invocationId as string;
  await page.screenshot({ path: `${OUT}/09-live-disconnected.png`, fullPage: true });
  await page.getByTestId('feed-toggle').click();
  await expect(page.getByTestId('feed-reconcile')).toContainText('reconnected');
  await expect(page.locator(`tr[data-id="${id}"]`)).toBeVisible();
  await page.screenshot({ path: `${OUT}/10-live-reconnected.png`, fullPage: true });
});
