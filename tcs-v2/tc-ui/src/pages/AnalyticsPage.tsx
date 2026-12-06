import { useQuery } from '@tanstack/react-query';
import { useEffect } from 'react';
import { useSearchParams } from 'react-router-dom';
import { ApiError, useApi } from '../api/client';
import { AnalyticsWidgetCard } from '../components/AnalyticsWidgetCard';
import { ErrorNotice, LoadingState } from '../components/ErrorNotice';
import { formatInstant, formatWindow, parseDuration } from '../utils/format';

export function AnalyticsPage() {
  const api = useApi();
  const [searchParams, setSearchParams] = useSearchParams();
  const optionsQuery = useQuery({ queryKey: ['analytics-options'], queryFn: () => api.analyticsOptions() });
  const widgetsQuery = useQuery({ queryKey: ['analytics-widgets'], queryFn: () => api.widgets() });
  const requestedWindow = searchParams.get('window');
  const options = optionsQuery.data;
  const requestedIsValid = Boolean(
    requestedWindow && parseDuration(requestedWindow) > 0 && options && parseDuration(requestedWindow) <= parseDuration(options.maxWindow),
  );
  const selectedWindow = requestedIsValid ? requestedWindow! : options?.defaultWindow;
  const analyticsQuery = useQuery({
    queryKey: ['analytics', selectedWindow],
    queryFn: () => api.analytics(selectedWindow!),
    enabled: Boolean(selectedWindow),
    refetchInterval: 15_000,
    placeholderData: (previous) => previous,
  });

  useEffect(() => {
    if (selectedWindow && requestedWindow !== selectedWindow) {
      setSearchParams({ window: selectedWindow }, { replace: true });
    }
  }, [requestedWindow, selectedWindow, setSearchParams]);

  const presets = options?.windowPresets?.filter((preset) => parseDuration(preset) <= parseDuration(options.maxWindow)) ?? [];
  const data = analyticsQuery.data;
  const widgets = new Map(widgetsQuery.data?.map((widget) => [widget.id, widget]));

  return (
    <div className="page-stack">
      <header className="page-header analytics-heading">
        <div>
          <p className="eyebrow">Общая картина · автоматическое обновление</p>
          <h1>Аналитика трейсов и операций</h1>
          <p>Настроенные показатели за общий период, без ручного запуска запроса.</p>
        </div>
        <div className="analytics-controls">
          <label htmlFor="analytics-window">Период</label>
          <select
            id="analytics-window"
            value={selectedWindow ?? ''}
            disabled={!options}
            onChange={(event) => setSearchParams({ window: event.target.value })}
          >
            {!selectedWindow && <option value="">Загрузка…</option>}
            {selectedWindow && !presets.includes(selectedWindow) && <option value={selectedWindow}>{formatWindow(selectedWindow)}</option>}
            {presets.map((preset) => <option value={preset} key={preset}>{formatWindow(preset)}</option>)}
          </select>
          <button
            type="button"
            className="button button-secondary"
            disabled={analyticsQuery.isFetching || widgetsQuery.isRefetching || !selectedWindow}
            onClick={() => {
              void analyticsQuery.refetch();
              if (widgetsQuery.isError) void widgetsQuery.refetch();
            }}
          >
            Обновить
          </button>
        </div>
      </header>
      {optionsQuery.error && <ErrorNotice error={optionsQuery.error} title="Не удалось загрузить периоды" />}
      {widgetsQuery.error && <ErrorNotice error={widgetsQuery.error} title="Не удалось загрузить описания виджетов" />}
      {requestedWindow && !requestedIsValid && options && (
        <div className="notice notice-warning" role="status">Период из ссылки недоступен; применен разрешенный период по умолчанию.</div>
      )}
      {data && (
        <div className="analytics-meta">
          <span>Данные на: {formatInstant(data.dataAsOf)}</span>
          <span>Обновлено: {formatInstant(new Date(analyticsQuery.dataUpdatedAt).toISOString())}</span>
          {analyticsQuery.isRefetching && <span role="status" className="quiet-refresh">Обновляем данные…</span>}
        </div>
      )}
      {analyticsQuery.isPending && <LoadingState>Вычисляем показатели…</LoadingState>}
      {analyticsQuery.error && !data && <ErrorNotice error={analyticsQuery.error} title="Не удалось загрузить аналитику" />}
      {analyticsQuery.error instanceof ApiError && analyticsQuery.error.status === 503 && (
        <p className="notice notice-warning">Сузьте период, добавьте критерий или уберите группировку.</p>
      )}
      {analyticsQuery.error && data && (
        <div className="notice notice-warning" role="alert">
          Не удалось обновить аналитику. Показаны последние успешно загруженные данные. Следующая автоматическая попытка запланирована.
        </div>
      )}
      {data?.warnings?.map((warning) => <div className="notice notice-warning" role="status" key={warning}>{warning}</div>)}
      {data && data.results?.length === 0 && (
        <div className="empty-state"><strong>Виджеты не настроены или отключены</strong><p>Администратор может добавить их в настройках.</p></div>
      )}
      {data && (
        <div className="analytics-grid">
          {data.results?.map((result) => (
            <AnalyticsWidgetCard
              key={result.id}
              result={result}
              widget={widgets.get(result.id)}
              metadataReady={widgetsQuery.isSuccess && widgets.has(result.id)}
              from={data.from ?? ''}
              to={data.to ?? ''}
            />
          ))}
        </div>
      )}
    </div>
  );
}
