import { expect, test } from '@playwright/test';
import type { Page } from '@playwright/test';
import { CODE_KEY, SESSION_KEY, loginScenario } from '../msw/fixtures';

const base = 'http://127.0.0.1:5173';
const issuer = 'https://idp.test/realms/tcs';
const clientId = 'tcs-ui-e2e';
const userStorageKey = `oidc.user:${issuer}:${clientId}`;
const richTrace = loginScenario.traces[1];
const richTraceId = richTrace.traceId!;

async function openApp(page: Page, path: string) {
  await page.route('**/*', async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    if (url.origin === base && request.resourceType() === 'document' && url.pathname !== '/e2e.html') {
      const response = await route.fetch({ url: `${base}/e2e.html` });
      await route.fulfill({ response });
      return;
    }
    await route.continue();
  });
  await page.addInitScript(({ issuer: authority, clientId: id, storageKey }) => {
    if (window.sessionStorage.getItem(storageKey)) return;
    const now = Math.floor(Date.now() / 1000);
    window.sessionStorage.setItem(storageKey, JSON.stringify({
      access_token: 'e2e-token',
      token_type: 'Bearer',
      scope: 'openid profile tcs.read',
      expires_at: now + 3600,
      profile: {
        sub: 'e2e-user',
        preferred_username: 'e2e.user',
        iss: authority,
        aud: id,
        exp: now + 3600,
        iat: now,
      },
    }));
  }, { issuer, clientId, storageKey: userStorageKey });
  await page.goto(path);
}

async function useToken(page: Page, accessToken: string) {
  await page.evaluate(({ storageKey, accessToken: token }) => {
    const stored = window.sessionStorage.getItem(storageKey);
    if (!stored) throw new Error('OIDC test user is missing');
    const user = JSON.parse(stored) as { access_token: string };
    user.access_token = token;
    window.sessionStorage.setItem(storageKey, JSON.stringify(user));
  }, { storageKey: userStorageKey, accessToken });
}

test('journey A: attribute search → load more → trace → native drawer → deep-link reload', async ({ page }) => {
  await openApp(page, '/');
  await expect(page.getByRole('heading', { name: 'Найдите цепочку вызовов' })).toBeVisible();
  await page.getByLabel('Ключ атрибута 1').fill(SESSION_KEY);
  await page.getByLabel('Значение 1').fill(loginScenario.session);
  await page.getByLabel('На странице').fill('1');
  await page.getByRole('button', { name: 'Найти трейсы' }).click();
  await expect(page.locator('.trace-table tbody tr')).toHaveCount(1);
  await page.getByRole('button', { name: 'Загрузить ещё' }).click();
  await expect(page.locator('.trace-table tbody tr')).toHaveCount(2);
  await expect(page.getByRole('button', { name: 'Загрузить ещё' })).toHaveCount(0);

  await page.getByRole('link', { name: /POST \/login\/otp/ }).click();
  await expect(page).toHaveURL(new RegExp(`/traces/${richTraceId}$`));
  const spanButton = page.getByRole('button', { name: 'Детали спана SecondFactorService.verify' });
  await spanButton.click();
  await expect(page.getByRole('dialog', { name: 'SecondFactorService.verify' })).toBeVisible();
  await expect(page).toHaveURL(new RegExp(`\\?span=${loginScenario.spanMatches.spanId}$`));
  await page.keyboard.press('Escape');
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await expect(spanButton).toBeFocused();

  await spanButton.click();
  await expect(page.getByRole('dialog')).toBeVisible();
  await page.reload();
  await expect(page.getByRole('dialog', { name: 'SecondFactorService.verify' })).toBeVisible();
  await expect(page.getByRole('treeitem', { selected: true })).toContainText('SecondFactorService.verify');
});

test('journey B: trace → business operation → shared timeline → linked span', async ({ page }) => {
  await openApp(page, `/traces/${richTraceId}`);
  await page.getByRole('link', { name: /idp\.login/ }).click();
  await expect(page.getByRole('heading', { name: 'idp.login', level: 1 })).toBeVisible();
  await expect(page.locator('.timeline-bar')).toHaveCount(3);
  await expect(page.locator('.timeline-bar.has-error')).toHaveCount(1);

  const tokenTrace = page.locator('.timeline-row').filter({ hasText: 'POST /oauth/token' });
  await tokenTrace.getByRole('link', { name: new RegExp(`${CODE_KEY}=`) }).click();
  await expect(page).toHaveURL(new RegExp(`/traces/${loginScenario.traces[2].traceId}\\?span=`));
  await expect(page.getByRole('dialog', { name: 'POST /oauth/token' })).toBeVisible();
});

test('journey C: invalid input without lookup, then dedicated 403 and helpful 503', async ({ page }) => {
  const lookupRequests: string[] = [];
  page.on('request', (request) => {
    if (/\/api\/v2\/(spans|traces)\//.test(new URL(request.url()).pathname)) lookupRequests.push(request.url());
  });
  await openApp(page, '/');
  await page.getByLabel('ID трейса или спана').fill('not-a-hex-id');
  await page.getByRole('button', { name: 'Открыть' }).click();
  await expect(page.getByText('Введите 32 hex-символа для трейса или 16 для спана')).toBeVisible();
  expect(lookupRequests).toEqual([]);

  await useToken(page, 'forbidden');
  await page.goto('/');
  const forbidden = page.getByRole('alert', { name: 'Недостаточно прав' });
  await expect(forbidden).toHaveCount(2);
  await expect(page.getByRole('button', { name: 'Войти под другой учётной записью' })).toHaveCount(2);

  await useToken(page, 'timeout');
  await page.reload();
  const timeout = page.getByRole('alert', { name: 'Запрос занял слишком много времени' });
  await expect(timeout).toHaveCount(2);
  for (const alert of await timeout.all()) {
    await expect(alert).toContainText('Добавьте критерий или сузьте временной диапазон');
    await expect(alert).toContainText('QUERY_TIMEOUT');
  }
});


test('review: placeholder contrast is measured above 4.5:1', async ({ page }) => {
  await openApp(page, '/');
  const input = page.getByLabel('ID трейса или спана');
  await expect(input).toBeVisible();
  const color = await input.evaluate((element) => getComputedStyle(element, '::placeholder').color);
  const channels = color.match(/\d+/g)?.map(Number).slice(0, 3);
  expect(channels).toHaveLength(3);
  const luminance = channels!.map((channel) => {
    const value = channel / 255;
    return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
  }).reduce((sum, value, index) => sum + value * [0.2126, 0.7152, 0.0722][index], 0);
  expect((1.05) / (luminance + 0.05)).toBeGreaterThanOrEqual(4.5);
});

test('review: late virtualized deep link and complete keyboard navigation in Chromium', async ({ page }) => {
  const lateSpanId = 'a000000000000027';
  await openApp(page, `/traces/0000002a0000000000000000000000ff?span=${lateSpanId}`);
  await expect(page.getByRole('dialog', { name: 'child-39' })).toBeVisible();
  const selected = page.getByRole('treeitem', { selected: true });
  await expect(selected).toBeVisible();
  await expect(selected).toContainText('child-39');
  expect(await page.locator('.waterfall-viewport').evaluate((element) => element.scrollTop)).toBeGreaterThan(0);
  expect(await page.getByRole('treeitem').count()).toBeLessThan(41);

  await page.keyboard.press('Escape');
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await page.locator('.span-select').first().focus();
  await page.keyboard.press('Home');
  await expect(page.getByRole('treeitem', { name: /POST \/login\/otp/ })).toBeFocused();
  await page.keyboard.press('ArrowDown');
  await expect(page.getByRole('treeitem', { name: /child-0/ })).toBeFocused();
  await page.keyboard.press('End');
  await expect(page.getByRole('treeitem', { name: /child-39/ })).toBeFocused();
  await page.keyboard.press('Home');
  const root = page.getByRole('treeitem', { name: /POST \/login\/otp/ });
  await expect(root).toBeFocused();
  await page.keyboard.press('ArrowLeft');
  await expect(root).toHaveAttribute('aria-expanded', 'false');
  await page.keyboard.press('ArrowRight');
  await expect(root).toHaveAttribute('aria-expanded', 'true');
  await page.keyboard.press('ArrowRight');
  await expect(page.getByRole('treeitem', { name: /child-0/ })).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(page.getByRole('dialog', { name: 'child-0' })).toBeVisible();
});


test('review: manual scroll evicts remembered row but Tab re-enters a visible treeitem', async ({ page }) => {
  await openApp(page, '/traces/0000002a0000000000000000000000ff');
  const tree = page.getByRole('tree', { name: 'Спаны трейса' });
  const root = page.getByRole('treeitem', { name: /POST \/login\/otp/ });
  await root.focus();
  await tree.evaluate((element) => {
    element.scrollTop = 20 * 64;
    element.dispatchEvent(new Event('scroll'));
  });
  await expect(root).toHaveCount(0);
  await expect(page.getByRole('treeitem', { name: /child-13/ })).toBeVisible();

  await page.getByRole('link', { name: '← К поиску' }).focus();
  await page.keyboard.press('Tab');
  const fallback = page.getByRole('treeitem', { name: /child-13/ });
  await expect(fallback).toBeFocused();
  await expect(fallback).toHaveAttribute('tabindex', '0');
  await expect(page.locator('[role="treeitem"][tabindex="0"]')).toHaveCount(1);
  expect(await page.getByRole('treeitem').count()).toBeLessThan(41);
  await page.keyboard.press('ArrowDown');
  await expect(page.getByRole('treeitem', { name: /child-14/ })).toBeFocused();
});
