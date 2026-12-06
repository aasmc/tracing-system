import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { delay, http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import type { ImportantTraceStatsResponse } from '../../api/client';
import { analyticsOptionsFixture } from '../msw/analytics';
import { encodeTraceCursor } from '../msw/cursor';
import {
  importantOperationFixtures,
  importantStatsFixture,
  importantTraceFixture,
  successfulImportantTraceFixture,
} from '../msw/important';
import { server } from '../msw/server';
import { renderApp } from './renderApp';

const importantTraceId = importantTraceFixture.traceId!;
const importantRuleId = '00000000-0000-4000-8000-000000000010';

describe('A8 — важные трейсы и операции', () => {
  it('загружает important default window, статистику, доступные badges и ссылку на waterfall', async () => {
    renderApp('/important');
    expect(await screen.findByRole('heading', { name: 'Важные трейсы и операции' })).toBeVisible();
    expect(screen.getByRole('link', { name: 'Важное' })).toBeVisible();
    await waitFor(() => expect(window.location.search).toContain('window=PT24H'));
    expect(screen.getByRole('tab', { name: 'Трейсы' })).toHaveAttribute('aria-selected', 'true');
    expect(await screen.findByRole('link', { name: 'POST /login/otp' })).toHaveAttribute('href', `/traces/${importantTraceId}`);
    expect(screen.getAllByText('Важный').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Ошибки авторизации').length).toBeGreaterThan(0);
    expect(screen.getByText('Ошибок: 1')).toBeVisible();
    expect(screen.getByText('Ошибок: 0')).toBeVisible();
    expect(screen.getByText(/50\s*%/)).toBeVisible();
  });

  it('использует important presets/max и сохраняет выбранное окно в URL', async () => {
    const user = userEvent.setup();
    server.use(http.get('*/api/v2/analytics/options', () => HttpResponse.json({
      ...analyticsOptionsFixture,
      importantDefaultWindow: 'PT6H',
      importantWindowPresets: ['PT5M', 'PT1H', 'PT6H', 'PT240H'],
    })));
    const windows: string[] = [];
    const listener = ({ request }: { request: Request }) => {
      const url = new URL(request.url);
      if (url.pathname === '/api/v2/important-traces/stats') windows.push(url.searchParams.get('window')!);
    };
    server.events.on('request:start', listener);
    try {
      renderApp('/important');
      const select = await screen.findByLabelText('Период');
      await waitFor(() => expect(select).toHaveValue('PT6H'));
      expect(screen.queryByRole('option', { name: '240 часов' })).not.toBeInTheDocument();
      await user.selectOptions(select, 'PT1H');
      await waitFor(() => expect(new URLSearchParams(window.location.search).get('window')).toBe('PT1H'));
      await waitFor(() => expect(windows).toContain('PT1H'));
    } finally {
      server.events.removeListener('request:start', listener);
    }
  });

  it('сериализует ruleId/errorsOnly и исключает успешную запись через API', async () => {
    const user = userEvent.setup();
    renderApp('/important');
    await screen.findByRole('link', { name: 'POST /login/otp' });
    const requests: URL[] = [];
    const listener = ({ request }: { request: Request }) => {
      const url = new URL(request.url);
      if (url.pathname.startsWith('/api/v2/important-traces')) requests.push(url);
    };
    server.events.on('request:start', listener);
    try {
      await user.selectOptions(screen.getByLabelText('Правило'), importantRuleId);
      await user.click(screen.getByLabelText('Только ошибки'));
      await waitFor(() => expect(screen.queryByRole('link', { name: 'POST /login' })).not.toBeInTheDocument());
      expect(screen.getByRole('link', { name: 'POST /login/otp' })).toBeVisible();
      expect(screen.getByText(/100\s*%/)).toBeVisible();
      expect(requests.some((url) => url.pathname === '/api/v2/important-traces' && url.searchParams.get('ruleId') === importantRuleId && url.searchParams.get('errorsOnly') === 'true')).toBe(true);
      expect(requests.some((url) => url.pathname === '/api/v2/important-traces/stats' && url.searchParams.get('ruleId') === importantRuleId && url.searchParams.get('errorsOnly') === 'true')).toBe(true);
      expect(new URLSearchParams(window.location.search).get('errorsOnly')).toBe('true');
    } finally {
      server.events.removeListener('request:start', listener);
    }
  });

  it('подгружает важные трейсы по opaque keyset cursor с bounded limit', async () => {
    const user = userEvent.setup();
    const cursors: (string | null)[] = [];
    const limits: (string | null)[] = [];
    server.use(http.get('*/api/v2/important-traces', ({ request }) => {
      const params = new URL(request.url).searchParams;
      cursors.push(params.get('cursor'));
      limits.push(params.get('limit'));
      return params.get('cursor')
        ? HttpResponse.json({ traces: [successfulImportantTraceFixture.summary], nextCursor: null })
        : HttpResponse.json({ traces: [importantTraceFixture.summary], nextCursor: encodeTraceCursor(importantTraceId) });
    }));
    renderApp('/important');
    await user.click(await screen.findByRole('button', { name: 'Загрузить ещё важные трейсы' }));
    await screen.findByRole('link', { name: 'POST /login' });
    expect(cursors).toEqual([null, encodeTraceCursor(importantTraceId)]);
    expect(limits).toEqual(['20', '20']);
    expect(screen.queryByRole('button', { name: 'Загрузить ещё важные трейсы' })).not.toBeInTheDocument();
  });

  it('поддерживает operations deep link, definition/errorsOnly и переход на timeline с partial metadata', async () => {
    const user = userEvent.setup();
    const requests: URL[] = [];
    const listener = ({ request }: { request: Request }) => {
      const url = new URL(request.url);
      if (url.pathname === '/api/v2/important-operations') requests.push(url);
    };
    server.events.on('request:start', listener);
    try {
      renderApp('/important?tab=operations&window=PT1H&errorsOnly=true&definition=idp.login');
      expect(await screen.findByRole('tab', { name: 'Операции' })).toHaveAttribute('aria-selected', 'true');
      expect(await screen.findByText('Частичная')).toBeVisible();
      expect(screen.getByText('Ошибочных трейсов: 1')).toBeVisible();
      expect(screen.queryByText('successful-session')).not.toBeInTheDocument();
      await waitFor(() => expect(requests.some((url) => url.searchParams.get('definition') === 'idp.login' && url.searchParams.get('errorsOnly') === 'true')).toBe(true));
      await user.click(screen.getByRole('link', { name: 'idp.login' }));
      expect(await screen.findByRole('heading', { name: 'idp.login', level: 1 })).toBeVisible();
      expect(screen.getByText('Важный')).toBeVisible();
      expect(screen.getByText(/Часть обычных трейсов уже недоступна/)).toBeVisible();
      expect(screen.getByText('Частичная')).toBeVisible();
      expect(screen.getByRole('heading', { name: 'Ход операции' })).toBeVisible();
    } finally {
      server.events.removeListener('request:start', listener);
    }
  });

  it('подгружает важные операции по keyset cursor', async () => {
    const user = userEvent.setup();
    const secondId = importantOperationFixtures[1].id!;
    server.use(http.get('*/api/v2/important-operations', ({ request }) => {
      const cursor = new URL(request.url).searchParams.get('cursor');
      return cursor
        ? HttpResponse.json({ operations: [importantOperationFixtures[1]], nextCursor: null })
        : HttpResponse.json({ operations: [importantOperationFixtures[0]], nextCursor: btoa(secondId) });
    }));
    renderApp('/important?tab=operations');
    await user.click(await screen.findByRole('button', { name: 'Загрузить ещё важные операции' }));
    expect(await screen.findByText('successful-session')).toBeVisible();
    expect(screen.queryByRole('button', { name: 'Загрузить ещё важные операции' })).not.toBeInTheDocument();
  });

  it('показывает нулевую errorRate и пустой результат', async () => {
    const zero: ImportantTraceStatsResponse = { ...importantStatsFixture, total: 0, errors: 0, errorRate: 0 };
    server.use(
      http.get('*/api/v2/important-traces/stats', () => HttpResponse.json(zero)),
      http.get('*/api/v2/important-traces', () => HttpResponse.json({ traces: [], nextCursor: null })),
    );
    renderApp('/important');
    expect(await screen.findByText(/0\s*%/)).toBeVisible();
    expect(await screen.findByText('Важные трейсы не найдены')).toBeVisible();
  });

  it('показывает loading и сохраняет прежнюю статистику при ошибке смены периода', async () => {
    const user = userEvent.setup();
    let fail = false;
    server.use(http.get('*/api/v2/important-traces/stats', async () => {
      if (fail) return HttpResponse.json({ title: 'QUERY_TIMEOUT', status: 503, code: 'QUERY_TIMEOUT' }, { status: 503 });
      await delay(100);
      return HttpResponse.json(importantStatsFixture);
    }));
    renderApp('/important');
    expect(await screen.findByText('Загружаем статистику…')).toBeVisible();
    expect(await screen.findByText(/50\s*%/)).toBeVisible();
    fail = true;
    await user.selectOptions(screen.getByLabelText('Период'), 'PT1H');
    expect(await screen.findByText(/Показаны последние успешные значения/)).toBeVisible();
    expect(screen.getByText(/50\s*%/)).toBeVisible();
  });

  it('existing trace detail показывает Важный, matched rule и expiry над waterfall', async () => {
    renderApp(`/traces/${importantTraceId}`);
    expect(await screen.findByRole('heading', { name: 'POST /login/otp', level: 1 })).toBeVisible();
    expect(screen.getByText('Важный')).toBeVisible();
    expect(screen.getByText('Ошибки авторизации')).toBeVisible();
    expect(screen.getByText(/Хранится до:/)).toBeVisible();
    expect(screen.getByRole('tree', { name: 'Спаны трейса' })).toBeVisible();
  });
});
