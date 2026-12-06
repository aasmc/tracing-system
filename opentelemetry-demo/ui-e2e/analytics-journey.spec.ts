import { expect, test, type Page } from '@playwright/test';

test('admin sees live analytics, windows and runtime widgets', async ({ page }, testInfo) => {
  const errors = collectErrors(page);
  await login(page, 'admin', required('ADMIN_USER_PASSWORD'));

  await expect(page.getByRole('heading', { name: 'Аналитика трейсов и операций' })).toBeVisible();
  for (const name of [
    'Demo: all traces',
    'Demo: bookstore traces',
    'Demo: all operations',
    'Demo: idp.login operations',
    'Demo: traces by client',
  ]) {
    const card = page.locator('.analytics-card').filter({ has: page.getByRole('heading', { name, exact: true }) });
    await expect(card).toBeVisible();
    if (name !== 'Demo: traces by client') {
      expect(Number(await card.locator('.scalar-values strong').first().textContent())).toBeGreaterThan(0);
    }
  }
  await expect(page.locator('.analytics-card').filter({ hasText: 'Demo: traces by client' })).toContainText('bookstore-web');

  for (const window of ['PT1M', 'PT5M', 'PT1H']) {
    const responsePromise = page.waitForResponse((response) => {
      const url = new URL(response.url());
      return url.pathname === '/api/v2/analytics' && url.searchParams.get('window') === window;
    });
    await page.locator('#analytics-window').selectOption(window);
    const response = await responsePromise;
    expect(response.status()).toBe(200);
    const body = await response.json();
    expect(body.window).toBe(window);
    expect(Date.parse(body.from)).toBeLessThan(Date.parse(body.to));
    await expect(page).toHaveURL(new RegExp(`\\?window=${window}$`));
  }

  const existing = required('LIVE_WIDGET_NAME');
  await page.getByRole('link', { name: 'Настройки', exact: true }).click();
  await expect(page.getByRole('heading', { name: existing, exact: true })).toBeVisible();
  await page.reload();
  await expect(page.getByRole('heading', { name: existing, exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Demo: successful user-000', exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Demo: downstream BadGateway errors', exact: true })).toBeVisible();

  const uiWidget = `UI widget ${Date.now()}`;
  await page.getByRole('button', { name: 'Новый виджет', exact: true }).click();
  await page.getByLabel('Название виджета').fill(uiWidget);
  await page.getByRole('button', { name: 'Добавить критерий', exact: true }).click();
  await page.getByLabel('Ключ критерия 1').fill('client_id');
  await page.getByLabel('Значение критерия 1').fill('bookstore-web');
  await page.getByRole('button', { name: 'Создать виджет', exact: true }).click();
  await expect(page.getByRole('heading', { name: uiWidget, exact: true })).toBeVisible();
  await page.getByRole('link', { name: 'Аналитика', exact: true }).click();
  const created = page.locator('.analytics-card').filter({ has: page.getByRole('heading', { name: uiWidget, exact: true }) });
  await expect(created).toBeVisible();
  expect(Number(await created.locator('.scalar-values strong').first().textContent())).toBeGreaterThan(0);
  await page.screenshot({ path: testInfo.outputPath('admin-analytics.png'), fullPage: true });
  expect(errors).toEqual([]);
});

test('demo cannot open or mutate administration settings', async ({ page }) => {
  const errors = collectErrors(page);
  await login(page, 'demo', required('DEMO_USER_PASSWORD'));
  await expect(page.getByRole('link', { name: 'Настройки', exact: true })).toHaveCount(0);
  await page.goto('/settings');
  await expect(page.getByRole('heading', { name: 'Недостаточно прав', exact: true })).toBeVisible();
  await expect(page.getByRole('alert')).toContainText('tcs.admin');
  expect(errors).toEqual([]);
});

test('important success/error, errorsOnly, waterfall and operation timeline use real data', async ({ page }, testInfo) => {
  const errors = collectErrors(page);
  const successTrace = required('SUCCESS_TRACE_ID');
  const errorTrace = required('ERROR_TRACE_ID');
  const importantSession = required('IMPORTANT_SESSION_ID');
  await login(page, 'demo', required('DEMO_USER_PASSWORD'));
  await page.goto('/important');
  await expect(page.getByRole('heading', { name: 'Важные трейсы и операции' })).toBeVisible();
  expect(Number(await page.locator('.important-stats article').first().locator('strong').textContent())).toBeGreaterThan(0);
  expect(Number(await page.getByLabel(/Трейсов с ошибками:/).textContent())).toBeGreaterThan(0);
  await page.getByLabel('Правило').selectOption({ label: 'Demo: successful user-000' });
  await expect(page.locator(`a[href="/traces/${successTrace}"]`)).toBeVisible();
  await page.getByLabel('Правило').selectOption({ label: 'Demo: downstream BadGateway errors' });
  await expect(page.locator(`a[href="/traces/${errorTrace}"]`)).toBeVisible();

  const successLink = page.locator(`a[href="/traces/${successTrace}"]`);
  const errorLink = page.locator(`a[href="/traces/${errorTrace}"]`);
  await page.getByLabel('Правило').selectOption('');
  for (let pageNumber = 1; (await successLink.count() === 0 || await errorLink.count() === 0) && pageNumber <= 10; pageNumber += 1) {
    const nextPageResponsePromise = page.waitForResponse((response) => {
      const url = new URL(response.url());
      return url.pathname === '/api/v2/important-traces' && url.searchParams.has('cursor')
        && !url.searchParams.has('ruleId') && url.searchParams.get('errorsOnly') !== 'true';
    });
    await page.getByRole('button', { name: 'Загрузить ещё важные трейсы', exact: true }).click();
    expect((await nextPageResponsePromise).status()).toBe(200);
  }
  await expect(successLink).toBeVisible();
  await expect(errorLink).toBeVisible();

  const errorsOnlyResponsePromise = page.waitForResponse((response) => {
    const url = new URL(response.url());
    return url.pathname === '/api/v2/important-traces'
      && url.searchParams.get('errorsOnly') === 'true' && !url.searchParams.has('ruleId');
  });
  await page.getByLabel('Только ошибки').click();
  const errorsOnlyResponse = await errorsOnlyResponsePromise;
  expect(errorsOnlyResponse.status()).toBe(200);
  const errorsOnlyBody = await errorsOnlyResponse.json();
  expect(errorsOnlyBody.traces.some((trace: { traceId: string }) => trace.traceId === successTrace)).toBe(false);
  expect(errorsOnlyBody.traces.some((trace: { traceId: string }) => trace.traceId === errorTrace)).toBe(true);
  await expect(page.getByLabel('Только ошибки')).toBeChecked();
  await expect(page).toHaveURL(/errorsOnly=true/);
  await expect(successLink).toHaveCount(0);
  await expect(errorLink).toBeVisible();
  await errorLink.click();
  await expect(page.getByRole('tree', { name: 'Спаны трейса' })).toBeVisible();
  await expect(page.locator('.trace-header')).toContainText('Важный');
  await expect(page.locator('.trace-header')).toContainText('Хранится до:');

  await page.goto('/important');
  await page.getByRole('tab', { name: 'Операции', exact: true }).click();
  const operation = page.locator('.important-table tr').filter({ hasText: importantSession });
  await expect(operation).toContainText('Важный');
  await operation.getByRole('link', { name: 'idp.login', exact: true }).click();
  await expect(page.locator('.operation-header')).toContainText('Важный');
  await expect(page.locator('.timeline-bar')).toHaveCount(3);
  await page.screenshot({ path: testInfo.outputPath('important-operation.png'), fullPage: true });
  expect(errors).toEqual([]);
});

async function login(page: Page, username: string, password: string) {
  await page.goto('/');
  await expect(page.locator('#username')).toBeVisible();
  await page.locator('#username').fill(username);
  await page.locator('#password').fill(password);
  await page.locator('#kc-login').click();
  await expect(page.locator('.account')).toContainText(username);
}

function collectErrors(page: Page): string[] {
  const errors: string[] = [];
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (message) => {
    if (message.type() === 'error') errors.push(message.text());
  });
  return errors;
}

function required(name: string): string {
  const value = process.env[name];
  if (!value) throw new Error(`${name} is required`);
  return value;
}
