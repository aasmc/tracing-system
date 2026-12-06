import { spawn } from 'node:child_process';
import { mkdir, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { chromium } from '@playwright/test';
import { launch } from 'chrome-launcher';
import { snapshot } from 'lighthouse';
import puppeteer from 'puppeteer-core';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const output = resolve(root, '.lighthouse');
const origin = 'http://127.0.0.1:5174';
const traceId = '0000002a000000000000000000000002';
const session = 'as-777-42';
const screens = [
  { name: 'analytics', path: '/?window=PT1H', readiness: 'analyticsCards' },
  { name: 'search', path: '/search', readiness: 'populatedSearch' },
  { name: 'trace-drawer', path: `/traces/${traceId}?span=00f067aa0ba902b7`, readiness: 'openDialog' },
  { name: 'operation', path: `/operations/idp.login?key=idp.auth_session_id&value=${session}`, readiness: 'operationBars' },
  { name: 'important-traces', path: '/important?window=PT24H', readiness: 'importantTraces' },
  { name: 'important-operations', path: '/important?tab=operations&window=PT24H', readiness: 'importantOperations' },
];

async function waitForServer() {
  for (let attempt = 0; attempt < 60; attempt += 1) {
    try {
      const response = await fetch(`${origin}/e2e.html`, { signal: AbortSignal.timeout(1000) });
      if (response.ok) return;
    } catch {
      // Vite is still starting.
    }
    await new Promise((resolveWait) => setTimeout(resolveWait, 250));
  }
  throw new Error('Vite did not start within 15 seconds');
}

async function assertScreenReadiness(page, screen) {
  const expected = new URL(screen.path, origin);
  const actual = new URL(page.url());
  if (`${actual.pathname}${actual.search}` !== `${expected.pathname}${expected.search}`) {
    throw new Error(`${screen.name}: wrong final URL ${page.url()}; expected ${expected.pathname}${expected.search}`);
  }
  const body = await page.evaluate(() => document.body.textContent ?? '');
  if (/Требуется вход|Ошибка конфигурации|Страница не найдена/.test(body)) {
    throw new Error(`${screen.name}: authentication/config/not-found screen is not an audit target`);
  }

  if (screen.readiness === 'analyticsCards') {
    await page.waitForFunction(() => document.querySelectorAll('.analytics-card').length === 3 &&
      document.body.textContent?.includes('Статистика по client_id'));
  } else if (screen.readiness === 'populatedSearch') {
    await page.waitForFunction(() => document.querySelectorAll('.trace-table tbody tr').length === 2);
  } else if (screen.readiness === 'openDialog') {
    await page.waitForFunction(() => {
      const dialog = document.querySelector('dialog');
      return dialog?.open === true &&
        document.querySelector('#span-details-title')?.textContent === 'SecondFactorService.verify' &&
        document.querySelectorAll('[role="treeitem"]').length > 0;
    });
  } else if (screen.readiness === 'operationBars') {
    await page.waitForFunction(() => document.querySelectorAll('.timeline-bar').length === 3 &&
      [...document.querySelectorAll('h1')].some((heading) => heading.textContent === 'idp.login'));
  } else if (screen.readiness === 'importantTraces') {
    await page.waitForFunction(() => document.querySelectorAll('.important-table tbody tr').length === 2 &&
      document.querySelector('.important-stats')?.textContent?.includes('Доля ошибок'));
  } else if (screen.readiness === 'importantOperations') {
    await page.waitForFunction(() => document.querySelectorAll('.important-table tbody tr').length === 2 &&
      document.body.textContent?.includes('Частичная'));
  } else {
    throw new Error(`${screen.name}: unknown readiness contract`);
  }
}

await mkdir(output, { recursive: true });
const server = spawn(process.execPath, [
  resolve(root, 'node_modules/vite/bin/vite.js'),
  '--host', '127.0.0.1',
  '--port', '5174',
  '--strictPort',
], { cwd: root, stdio: 'pipe' });
let serverErrors = '';
server.stderr.on('data', (chunk) => { serverErrors += String(chunk); });
let chrome;
let browser;

try {
  await waitForServer();
  chrome = await launch({
    chromePath: chromium.executablePath(),
    chromeFlags: ['--headless=new', '--no-sandbox', '--disable-dev-shm-usage'],
  });
  browser = await puppeteer.connect({ browserURL: `http://127.0.0.1:${chrome.port}` });
  let failed = false;
  for (const screen of screens) {
    const page = await browser.newPage();
    const fixtureUrl = `${origin}/e2e.html?__path=${encodeURIComponent(screen.path)}`;
    await page.goto(fixtureUrl, { waitUntil: 'networkidle0' });

    if (screen.readiness === 'populatedSearch') {
      await page.waitForSelector('.criterion-row input');
      await page.type('.criterion-row input', 'idp.auth_session_id');
      await page.type('.criterion-value input', session);
      await page.evaluate(() => {
        const button = [...document.querySelectorAll('button')].find((item) => item.textContent === 'Найти трейсы');
        if (!(button instanceof HTMLButtonElement)) throw new Error('Search submit is unavailable');
        button.click();
      });
    }
    await assertScreenReadiness(page, screen);

    const result = await snapshot(page, {
      onlyCategories: ['accessibility'],
      output: 'json',
      logLevel: 'error',
      formFactor: 'desktop',
      screenEmulation: { mobile: false, width: 1280, height: 720, deviceScaleFactor: 1, disabled: false },
      disableStorageReset: true,
    });
    if (!result) throw new Error(`Lighthouse returned no result for ${screen.name}`);
    await assertScreenReadiness(page, screen);
    const { lhr, report } = result;
    if (lhr.finalDisplayedUrl !== page.url()) {
      throw new Error(`${screen.name}: Lighthouse URL ${lhr.finalDisplayedUrl} differs from ready page ${page.url()}`);
    }
    await writeFile(resolve(output, `${screen.name}.json`), typeof report === 'string' ? report : JSON.stringify(lhr));
    const score = lhr.categories.accessibility?.score;
    const percent = Math.round((score ?? 0) * 100);
    console.log(`${screen.name}: accessibility=${percent}; ready=${screen.readiness}; finalUrl=${lhr.finalDisplayedUrl}`);
    const accessibilityAudits = new Set(
      (lhr.categories.accessibility?.auditRefs ?? []).map((audit) => audit.id),
    );
    for (const audit of Object.values(lhr.audits)) {
      if (accessibilityAudits.has(audit.id) && audit.score === 0 && audit.scoreDisplayMode !== 'notApplicable') {
        console.log(`  FAIL ${audit.id}: ${audit.title}`);
      }
    }
    if (score === null || score === undefined || score < 0.9) failed = true;
    await page.close();
  }
  if (failed) process.exitCode = 1;
} catch (error) {
  if (serverErrors) console.error(serverErrors);
  throw error;
} finally {
  if (browser) await browser.disconnect();
  if (chrome) await chrome.kill();
  server.kill('SIGTERM');
}
