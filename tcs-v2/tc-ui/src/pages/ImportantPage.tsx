import { useInfiniteQuery, useQuery } from '@tanstack/react-query';
import { useEffect, useRef } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useApi } from '../api/client';
import { ErrorNotice, LoadingState } from '../components/ErrorNotice';
import { ImportantOperationsTable } from '../components/ImportantOperationsTable';
import { ImportantStatsCards } from '../components/ImportantStatsCards';
import { ImportantTracesTable } from '../components/ImportantTracesTable';
import { formatWindow, parseDuration } from '../utils/format';

type ImportantTab = 'traces' | 'operations';
const PAGE_SIZE = 20;

export function ImportantPage() {
  const api = useApi();
  const [searchParams, setSearchParams] = useSearchParams();
  const tab: ImportantTab = searchParams.get('tab') === 'operations' ? 'operations' : 'traces';
  const errorsOnly = searchParams.get('errorsOnly') === 'true';
  const ruleId = searchParams.get('ruleId') || undefined;
  const definition = searchParams.get('definition') || undefined;
  const optionsQuery = useQuery({ queryKey: ['analytics-options'], queryFn: () => api.analyticsOptions() });
  const rulesQuery = useQuery({ queryKey: ['important-rules'], queryFn: () => api.importantRules() });
  const definitionsQuery = useQuery({ queryKey: ['operation-definitions'], queryFn: () => api.definitions() });
  const requestedWindow = searchParams.get('window');
  const options = optionsQuery.data;
  const requestedIsValid = Boolean(requestedWindow && parseDuration(requestedWindow) > 0 && options && parseDuration(requestedWindow) <= parseDuration(options.importantMaxWindow));
  const selectedWindow = requestedIsValid ? requestedWindow! : options?.importantDefaultWindow;

  useEffect(() => {
    if (selectedWindow && requestedWindow !== selectedWindow) {
      const next = new URLSearchParams(searchParams);
      next.set('window', selectedWindow);
      setSearchParams(next, { replace: true });
    }
  }, [requestedWindow, searchParams, selectedWindow, setSearchParams]);

  const statsQuery = useQuery({
    queryKey: ['important-stats', selectedWindow, ruleId, errorsOnly],
    queryFn: () => api.importantStats({ window: selectedWindow!, ruleId, errorsOnly }),
    enabled: Boolean(selectedWindow),
    placeholderData: (previous) => previous,
  });
  const lastStats = useRef<typeof statsQuery.data>(undefined);
  if (statsQuery.data) lastStats.current = statsQuery.data;
  const statsData = statsQuery.data ?? lastStats.current;
  const from = statsData?.from ?? undefined;
  const to = statsData?.to ?? undefined;
  const tracesQuery = useInfiniteQuery({
    queryKey: ['important-traces', selectedWindow, from, to, ruleId, errorsOnly],
    queryFn: ({ pageParam }) => api.importantTraces({
      criteria: [], from, to, ruleId, errorsOnly, limit: PAGE_SIZE, cursor: pageParam,
    }),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
    enabled: tab === 'traces' && Boolean(from && to),
  });
  const operationsQuery = useInfiniteQuery({
    queryKey: ['important-operations', from, to, definition, errorsOnly],
    queryFn: ({ pageParam }) => api.importantOperations({
      from, to, definition, errorsOnly, limit: PAGE_SIZE, cursor: pageParam,
    }),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
    enabled: tab === 'operations' && Boolean(from && to),
  });

  const updateParam = (key: string, value: string | null) => {
    const next = new URLSearchParams(searchParams);
    if (value) next.set(key, value);
    else next.delete(key);
    setSearchParams(next);
  };
  const selectTab = (nextTab: ImportantTab) => updateParam('tab', nextTab === 'traces' ? null : nextTab);
  const presets = options?.importantWindowPresets?.filter((preset) => parseDuration(preset) <= parseDuration(options.importantMaxWindow)) ?? [];
  const traces = tracesQuery.data?.pages.flatMap((page) => page.traces ?? []) ?? [];
  const operations = operationsQuery.data?.pages.flatMap((page) => page.operations ?? []) ?? [];

  return (
    <div className="page-stack">
      <header className="page-header">
        <p className="eyebrow">Длительное хранение · только чтение</p>
        <h1>Важные трейсы и операции</h1>
        <p>Данные сохраняются после обычного окна согласно правилам важности. Истёкшие записи не включаются.</p>
      </header>
      {optionsQuery.error && <ErrorNotice error={optionsQuery.error} title="Не удалось загрузить периоды" />}
      {rulesQuery.error && <ErrorNotice error={rulesQuery.error} title="Не удалось загрузить правила" />}
      {definitionsQuery.error && <ErrorNotice error={definitionsQuery.error} title="Не удалось загрузить определения" />}
      {statsQuery.isPending && <LoadingState>Загружаем статистику…</LoadingState>}
      {statsQuery.error && !statsData && <ErrorNotice error={statsQuery.error} title="Не удалось загрузить статистику" />}
      {statsQuery.error && statsData && <div className="notice notice-warning" role="alert">Не удалось обновить статистику. Показаны последние успешные значения.</div>}
      {statsData && <ImportantStatsCards stats={statsData} />}

      <div className="important-tabs" role="tablist" aria-label="Тип важных данных" onKeyDown={(event) => {
        if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
        event.preventDefault();
        const next: ImportantTab = event.key === 'Home' ? 'traces' : event.key === 'End' ? 'operations' : tab === 'traces' ? 'operations' : 'traces';
        selectTab(next);
        document.getElementById(`important-tab-${next}`)?.focus();
      }}>
        <button id="important-tab-traces" role="tab" type="button" aria-selected={tab === 'traces'} aria-controls="important-traces-panel" tabIndex={tab === 'traces' ? 0 : -1} onClick={() => selectTab('traces')}>Трейсы</button>
        <button id="important-tab-operations" role="tab" type="button" aria-selected={tab === 'operations'} aria-controls="important-operations-panel" tabIndex={tab === 'operations' ? 0 : -1} onClick={() => selectTab('operations')}>Операции</button>
      </div>

      <section className="panel important-filters" aria-label="Фильтры важных данных">
        <div className="field"><label htmlFor="important-window">Период</label><select id="important-window" value={selectedWindow ?? ''} disabled={!options} onChange={(event) => updateParam('window', event.target.value)}>{!selectedWindow && <option value="">Загрузка…</option>}{selectedWindow && !presets.includes(selectedWindow) && <option value={selectedWindow}>{formatWindow(selectedWindow)}</option>}{presets.map((preset) => <option value={preset} key={preset}>{formatWindow(preset)}</option>)}</select></div>
        {tab === 'traces' && <div className="field"><label htmlFor="important-rule">Правило</label><select id="important-rule" value={ruleId ?? ''} onChange={(event) => updateParam('ruleId', event.target.value || null)}><option value="">Все правила</option>{rulesQuery.data?.map((rule) => <option value={rule.id} key={rule.id}>{rule.name}</option>)}</select></div>}
        {tab === 'operations' && <div className="field"><label htmlFor="important-definition">Определение</label><select id="important-definition" value={definition ?? ''} onChange={(event) => updateParam('definition', event.target.value || null)}><option value="">Все определения</option>{definitionsQuery.data?.map((item) => <option value={item.name} key={item.name}>{item.name}</option>)}</select></div>}
        <label className="checkbox-field"><input type="checkbox" checked={errorsOnly} onChange={(event) => updateParam('errorsOnly', event.target.checked ? 'true' : null)} /> Только ошибки</label>
      </section>

      {tab === 'traces' ? (
        <section className="panel" id="important-traces-panel" role="tabpanel" aria-labelledby="important-tab-traces">
          <h2>Важные трейсы</h2>
          {tracesQuery.isPending && <LoadingState>Загружаем важные трейсы…</LoadingState>}
          {tracesQuery.error && !traces.length && <ErrorNotice error={tracesQuery.error} title="Не удалось загрузить важные трейсы" />}
          {tracesQuery.error && traces.length > 0 && <div className="notice notice-warning" role="alert">Список не обновлён; показаны последние загруженные трейсы.</div>}
          {tracesQuery.data && <ImportantTracesTable traces={traces} hasNextPage={tracesQuery.hasNextPage} loadingMore={tracesQuery.isFetchingNextPage} onLoadMore={() => void tracesQuery.fetchNextPage()} />}
        </section>
      ) : (
        <section className="panel" id="important-operations-panel" role="tabpanel" aria-labelledby="important-tab-operations">
          <h2>Важные операции</h2>
          {operationsQuery.isPending && <LoadingState>Загружаем важные операции…</LoadingState>}
          {operationsQuery.error && !operations.length && <ErrorNotice error={operationsQuery.error} title="Не удалось загрузить важные операции" />}
          {operationsQuery.error && operations.length > 0 && <div className="notice notice-warning" role="alert">Список не обновлён; показаны последние загруженные операции.</div>}
          {operationsQuery.data && <ImportantOperationsTable operations={operations} definitions={definitionsQuery.data ?? []} hasNextPage={operationsQuery.hasNextPage} loadingMore={operationsQuery.isFetchingNextPage} onLoadMore={() => void operationsQuery.fetchNextPage()} />}
        </section>
      )}
    </div>
  );
}
