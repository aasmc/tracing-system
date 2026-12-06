import { act, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AnalyticsResponse } from '../../api/client';
import { analyticsOptionsFixture, analyticsWidgetFixtures } from '../msw/analytics';
import { server } from '../msw/server';
import { renderApp } from './renderApp';

function analyticsResponse(results: AnalyticsResponse['results']): AnalyticsResponse {
  return {
    window: 'PT1H',
    from: '2026-11-28T09:00:01Z',
    to: '2026-11-28T10:00:01Z',
    dataAsOf: '2026-11-28T10:00:01Z',
    warnings: [],
    results,
  };
}

describe('A7 — analytics dashboard', () => {
  afterEach(() => vi.useRealTimers());

  it('автоматически загружает options/widgets/analytics и показывает scalar/group карточки', async () => {
    const paths: string[] = [];
    const listener = ({ request }: { request: Request }) => paths.push(new URL(request.url).pathname);
    server.events.on('request:start', listener);
    try {
      renderApp('/');
      expect(await screen.findByRole('heading', { name: 'Аналитика трейсов и операций' })).toBeVisible();
      expect(await screen.findByRole('heading', { name: 'Статистика по client_id' })).toBeVisible();
      expect(screen.getByRole('link', { name: 'bookstore' })).toBeVisible();
      expect(screen.getByRole('heading', { name: 'Ошибки второго фактора' })).toBeVisible();
      expect(screen.getByText('auth.factor = SMS')).toBeVisible();
      expect(screen.getByText('4')).toBeVisible();
      expect(screen.getByText('2', { selector: '.scalar-values strong' })).toBeVisible();
      await waitFor(() => expect(window.location.search).toBe('?window=PT1H'));
      expect(paths).toContain('/api/v2/analytics/options');
      expect(paths).toContain('/api/v2/analytics/widgets');
      expect(paths.filter((path) => path === '/api/v2/analytics')).toHaveLength(1);
      expect(screen.getByText(/Данные на:/)).toBeVisible();
    } finally {
      server.events.removeListener('request:start', listener);
    }
  });

  it('строит пресеты из options, скрывает больше max и перезагружает все карточки при смене URL window', async () => {
    const user = userEvent.setup();
    server.use(http.get('*/api/v2/analytics/options', () => HttpResponse.json({
      ...analyticsOptionsFixture,
      defaultWindow: 'PT5M',
      windowPresets: ['PT1M', 'PT5M', 'PT2H'],
    })));
    const windows: string[] = [];
    const listener = ({ request }: { request: Request }) => {
      const url = new URL(request.url);
      if (url.pathname === '/api/v2/analytics') windows.push(url.searchParams.get('window')!);
    };
    server.events.on('request:start', listener);
    try {
      renderApp('/');
      const select = await screen.findByLabelText('Период');
      await waitFor(() => expect(select).toHaveValue('PT5M'));
      expect(screen.getByRole('option', { name: '1 минута' })).toBeVisible();
      expect(screen.getByRole('option', { name: '5 минут' })).toBeVisible();
      expect(screen.queryByRole('option', { name: '2 часа' })).not.toBeInTheDocument();
      await user.selectOptions(select, 'PT1M');
      await waitFor(() => expect(window.location.search).toBe('?window=PT1M'));
      await waitFor(() => expect(windows).toContain('PT1M'));
      expect(windows[0]).toBe('PT5M');
    } finally {
      server.events.removeListener('request:start', listener);
    }
  });

  it('сохраняет последние данные при временной ошибке и предлагает ручное обновление', async () => {
    const user = userEvent.setup();
    renderApp('/');
    expect(await screen.findByRole('heading', { name: 'Статистика по client_id' })).toBeVisible();
    server.use(http.get('*/api/v2/analytics', () => HttpResponse.json({
      title: 'QUERY_TIMEOUT', status: 503, code: 'QUERY_TIMEOUT', detail: 'timeout',
    }, { status: 503 })));
    await user.click(screen.getByRole('button', { name: 'Обновить' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Показаны последние успешно загруженные данные');
    expect(screen.getByRole('heading', { name: 'Статистика по client_id' })).toBeVisible();
    expect(screen.getByRole('link', { name: 'bookstore' })).toBeVisible();
    expect(screen.getByRole('button', { name: 'Обновить' })).toBeEnabled();
  });

  it('при failed widgets и successful analytics помечает unknown фильтры, блокирует drill-down и восстанавливает criteria после reload', async () => {
    const user = userEvent.setup();
    let widgetsFail = true;
    let analyticsFail = false;
    const results: AnalyticsResponse['results'] = [
      {
        id: '00000000-0000-4000-8000-000000000002', name: 'Ошибки второго фактора', metricType: 'TRACES',
        traceCount: 4, operationCount: null, errorCount: 1, groups: [], groupsTruncated: false,
      },
      {
        id: '00000000-0000-4000-8000-000000000001', name: 'Статистика по client_id', metricType: 'TRACES', groupByKey: 'client_id',
        traceCount: null, operationCount: null, errorCount: null,
        groups: [{ value: 'bookstore', count: 3, errorCount: 1 }], groupsTruncated: false,
      },
    ];
    server.use(
      http.get('*/api/v2/analytics/widgets', () => widgetsFail
        ? HttpResponse.json({ title: 'QUERY_TIMEOUT', status: 503, code: 'QUERY_TIMEOUT', detail: 'metadata timeout' }, { status: 503 })
        : HttpResponse.json(analyticsWidgetFixtures)),
      http.get('*/api/v2/analytics', () => analyticsFail
        ? HttpResponse.json({ title: 'QUERY_TIMEOUT', status: 503, code: 'QUERY_TIMEOUT', detail: 'analytics timeout' }, { status: 503 })
        : HttpResponse.json(analyticsResponse(results))),
    );
    renderApp('/');
    const heading = await screen.findByRole('heading', { name: 'Ошибки второго фактора' });
    const card = heading.closest('article')!;
    expect(within(card).getByText(/Фильтры неизвестны/)).toBeVisible();
    expect(within(card).queryByText('Все значения')).not.toBeInTheDocument();
    expect(within(card).queryByRole('link')).not.toBeInTheDocument();
    expect(within(screen.getByRole('heading', { name: 'Статистика по client_id' }).closest('article')!).queryByRole('link')).not.toBeInTheDocument();

    analyticsFail = true;
    await user.click(screen.getByRole('button', { name: 'Обновить' }));
    expect(await screen.findByText(/Показаны последние успешно загруженные данные/)).toBeVisible();
    expect(within(card).getByText('4')).toBeVisible();
    expect(within(card).queryByRole('link')).not.toBeInTheDocument();

    widgetsFail = false;
    analyticsFail = false;
    await user.click(screen.getByRole('button', { name: 'Обновить' }));
    const link = await within(card).findByRole('link', { name: 'Открыть отфильтрованный поиск' });
    const params = new URL(link.getAttribute('href')!, 'http://tcs.test').searchParams;
    expect(params.getAll('attr.auth.factor')).toEqual(['SMS']);
    expect(within(card).getByText('auth.factor = SMS')).toBeVisible();
  });

  it('при первичной analytics 503 сохраняет общий ErrorNotice и явно предлагает все способы снизить нагрузку', async () => {
    server.use(http.get('*/api/v2/analytics', () => HttpResponse.json({
      title: 'QUERY_TIMEOUT', status: 503, code: 'QUERY_TIMEOUT', detail: 'timeout',
    }, { status: 503 })));
    renderApp('/');
    expect(await screen.findByRole('alert', { name: 'Запрос занял слишком много времени' })).toHaveTextContent('QUERY_TIMEOUT');
    expect(await screen.findByText('Сузьте период, добавьте критерий или уберите группировку.')).toBeVisible();
  });

  it('автообновляется каждые 15 секунд без overlapping requests', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    renderApp('/');
    expect(await screen.findByRole('heading', { name: 'Статистика по client_id' })).toBeVisible();
    let calls = 0;
    let active = 0;
    let maximumActive = 0;
    let release: (() => void) | undefined;
    server.use(http.get('*/api/v2/analytics', async () => {
      calls += 1;
      active += 1;
      maximumActive = Math.max(maximumActive, active);
      await new Promise<void>((resolve) => { release = resolve; });
      active -= 1;
      return HttpResponse.json(analyticsResponse([]));
    }));

    await act(() => vi.advanceTimersByTimeAsync(15_000));
    expect(calls).toBe(1);
    await act(() => vi.advanceTimersByTimeAsync(15_000));
    expect(calls).toBe(1);
    expect(maximumActive).toBe(1);
    await act(async () => { release?.(); await Promise.resolve(); });
    await act(() => vi.advanceTimersByTimeAsync(15_000));
    expect(calls).toBe(2);
    expect(maximumActive).toBe(1);
    await act(async () => { release?.(); await Promise.resolve(); });
  });

  it('строит drill-down с фактическими from/to и AND-критериями, включая значение группы', async () => {
    renderApp('/');
    expect(await screen.findByRole('heading', { name: 'Ошибки второго фактора' })).toBeVisible();
    const scalar = screen.getByRole('link', { name: 'Открыть отфильтрованный поиск' });
    const scalarParams = new URL(scalar.getAttribute('href')!, 'http://tcs.test').searchParams;
    expect(scalarParams.get('from')).toBe('2026-11-28T09:00:01.000Z');
    expect(scalarParams.get('to')).toBe('2026-11-28T10:00:01.000Z');
    expect(scalarParams.getAll('attr.auth.factor')).toEqual(['SMS']);

    const groupParams = new URL(screen.getByRole('link', { name: 'bookstore' }).getAttribute('href')!, 'http://tcs.test').searchParams;
    expect(groupParams.getAll('attr.client_id')).toEqual(['bookstore']);
    expect(groupParams.get('from')).toBe(scalarParams.get('from'));
  });

  it('показывает zero/empty, 20-group cap и groupsTruncated', async () => {
    server.use(http.get('*/api/v2/analytics', () => HttpResponse.json(analyticsResponse([
      {
        id: '00000000-0000-4000-8000-000000000002', name: 'Пустой scalar', metricType: 'TRACES',
        traceCount: 0, operationCount: null, errorCount: 0, groups: [], groupsTruncated: false,
      },
      {
        id: '00000000-0000-4000-8000-000000000001', name: 'Много групп', metricType: 'TRACES', groupByKey: 'client_id',
        traceCount: null, operationCount: null, errorCount: null,
        groups: Array.from({ length: 21 }, (_, index) => ({ value: `client-${index}`, count: 21 - index, errorCount: 0 })),
        groupsTruncated: true,
      },
      {
        id: '00000000-0000-4000-8000-000000000003', name: 'Пустые группы', metricType: 'TRACES', groupByKey: 'client_id',
        traceCount: null, operationCount: null, errorCount: null, groups: [], groupsTruncated: false,
      },
    ]))));
    renderApp('/');
    expect(await screen.findByText('Нулевое значение за выбранный период.')).toBeVisible();
    expect(screen.getByText('Нет данных за выбранный период')).toBeVisible();
    expect(screen.getByText('Показаны первые 20 групп из большего числа значений.')).toBeVisible();
    expect(screen.getAllByRole('row')).toHaveLength(21);
    expect(screen.queryByText('client-20')).not.toBeInTheDocument();
  });
});
