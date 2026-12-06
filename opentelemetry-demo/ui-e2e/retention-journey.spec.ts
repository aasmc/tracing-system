import { expect, test, type Page } from '@playwright/test';

test('important trace and partial operation survive ordinary expiry and disappear after important expiry', async ({ page }, testInfo) => {
  const traceId = required('RETENTION_TRACE_ID');
  const sessionId = required('RETENTION_SESSION_ID');
  const pageErrors: string[] = [];
  page.on('pageerror', (error) => pageErrors.push(error.message));
  await login(page);
  const expiredListResponsePromise = process.env.EXPECT_EXPIRED === 'true'
    ? page.waitForResponse((response) => new URL(response.url()).pathname === '/api/v2/important-traces')
    : null;
  await page.goto('/important');

  if (expiredListResponsePromise) {
    const response = await expiredListResponsePromise;
    expect(response.status()).toBe(200);
    const body = await response.json();
    expect(body.traces.some((trace: { traceId: string }) => trace.traceId === traceId)).toBe(false);
    const panel = page.locator('#important-traces-panel');
    await expect(panel.locator('.loading-state')).toHaveCount(0);
    await expect(panel.locator('.empty-state')).toContainText('Важные трейсы не найдены');
    await expect(panel.getByRole('alert')).toHaveCount(0);
    await expect(page.locator(`a[href="/traces/${traceId}"]`)).toHaveCount(0);
    await page.goto(`/traces/${traceId}`);
    await expect(page.getByRole('alert')).toContainText('TRACE_NOT_FOUND');
    await expect(page.getByRole('alert')).toContainText('HTTP 404');
  } else {
    const link = page.locator(`a[href="/traces/${traceId}"]`);
    await expect(link).toBeVisible();
    await expect(link.locator('..')).toContainText('Важный');
    await link.click();
    await expect(page.getByRole('tree', { name: 'Спаны трейса' })).toBeVisible();
    await expect(page.locator('.trace-header')).toContainText('Важный');
    await expect(page.locator('.trace-header')).toContainText('Хранится до:');
    await page.goto(`/operations/idp.login?key=idp.auth_session_id&value=${encodeURIComponent(sessionId)}`);
    await expect(page.locator('.operation-header')).toContainText('Важный');
    await expect(page.locator('.operation-header')).toContainText('Частичная');
    await expect(page.locator('.timeline-bar')).toHaveCount(1);
  }
  await page.screenshot({ path: testInfo.outputPath(`retention-${process.env.EXPECT_EXPIRED === 'true' ? 'expired' : 'survived'}.png`), fullPage: true });
  expect(pageErrors).toEqual([]);
});

async function login(page: Page) {
  await page.goto('/');
  await expect(page.locator('#username')).toBeVisible();
  await page.locator('#username').fill('demo');
  await page.locator('#password').fill(required('DEMO_USER_PASSWORD'));
  await page.locator('#kc-login').click();
  await expect(page.locator('.account')).toContainText('demo');
}

function required(name: string): string {
  const value = process.env[name];
  if (!value) throw new Error(`${name} is required`);
  return value;
}
