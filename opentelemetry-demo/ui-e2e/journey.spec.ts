import { expect, test } from '@playwright/test';

test('real Keycloak login, attribute search, operation, traces and deep-linked span', async ({ page }, testInfo) => {
  const password = required('DEMO_USER_PASSWORD');
  const sessionId = required('L09_SESSION_ID');
  const traceIds = required('L09_TRACE_IDS').split(',');
  const secondTraceId = required('L09_OTP_TRACE_ID');
  const secondSpanId = required('L09_OTP_SPAN_ID');
  expect(traceIds).toHaveLength(3);

  const browserErrors: string[] = [];
  page.on('pageerror', (error) => browserErrors.push(error.message));
  page.on('console', (message) => {
    if (message.type() === 'error') browserErrors.push(message.text());
  });

  await page.goto('/');
  await expect(page.locator('#username')).toBeVisible();
  await expect(page).toHaveURL(/localhost:9080\/realms\/tcs\/protocol\/openid-connect\/auth/);
  await page.locator('#username').fill('demo');
  await page.locator('#password').fill(password);
  await page.locator('#kc-login').click();
  await expect(page.locator('.account')).toContainText('demo');
  await page.getByRole('link', { name: 'Поиск', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Найдите цепочку вызовов' })).toBeVisible();

  await page.locator('#criterion-key-1').fill('idp.auth_session_id');
  await page.locator('#criterion-value-1').fill(sessionId);
  await page.getByRole('button', { name: 'Найти трейсы', exact: true }).click();
  await expect(page.locator('.trace-table tbody tr')).toHaveCount(2);
  await expect(page.locator('.results-panel .count-badge')).toHaveText('2');
  await expect(page.locator('#searchable-attribute-keys option[value="otp.attempt"]')).toHaveCount(0);

  await page.locator('#operation-definition').selectOption('idp.login');
  await page.locator('#operation-key').selectOption('idp.auth_session_id');
  await page.locator('#operation-value').fill(sessionId);
  await page.getByRole('button', { name: 'Показать операцию' }).click();
  await expect(page).toHaveURL(new RegExp(`/operations/idp\\.login\\?.*value=${sessionId}`));
  await expect(page.locator('.operation-header h1')).toHaveText('idp.login');
  await expect(page.locator('.timeline-bar')).toHaveCount(3);
  await expect(page.locator('.operation-header .summary-grid')).toContainText('3');
  await page.screenshot({ path: testInfo.outputPath('l09-operation.png'), fullPage: true });

  for (const traceId of traceIds) {
    const bar = page.locator(`.timeline-row:has(code:text-is("${traceId}")) .timeline-bar`);
    await expect(bar).toBeVisible();
    await bar.click();
    await expect(page).toHaveURL(new RegExp(`/traces/${traceId}$`));
    await expect(page.getByRole('tree', { name: 'Спаны трейса' })).toBeVisible();
    await expect(page.locator('.trace-header code')).toContainText(traceId);
    await page.goBack();
    await expect(page.locator('.timeline-bar')).toHaveCount(3);
  }

  await page.goto(`/traces/${secondTraceId}?span=${secondSpanId}`);
  const drawer = page.locator('dialog.span-drawer[open]');
  await expect(drawer).toBeVisible();
  await expect(drawer.locator('.drawer-header code')).toHaveText(secondSpanId);
  await expect(drawer.locator('.attribute-list dt', { hasText: 'otp.attempt' })).toBeVisible();
  await expect(page).toHaveURL(new RegExp(`/traces/${secondTraceId}\\?span=${secondSpanId}$`));
  await page.screenshot({ path: testInfo.outputPath('l09-span.png'), fullPage: true });
  expect(browserErrors).toEqual([]);
});

function required(name: string): string {
  const value = process.env[name];
  if (!value) throw new Error(`${name} is required`);
  return value;
}
