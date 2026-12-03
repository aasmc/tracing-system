import { Link } from 'react-router-dom';
import type { SearchResult } from '../api/client';
import { formatInstant, formatNanos, parseDuration } from '../utils/format';
import { LoadingState } from './ErrorNotice';

export function TraceResultsTable({ pages, hasNextPage, loadingMore, onLoadMore }: {
  pages: SearchResult[];
  hasNextPage: boolean;
  loadingMore: boolean;
  onLoadMore: () => void;
}) {
  const traces = pages.flatMap((page) => page.page.traces ?? []);
  const warnings = [...new Set(pages.flatMap((page) => page.warnings))];

  return (
    <section className="panel results-panel" aria-labelledby="trace-results-title">
      <div className="section-heading">
        <h2 id="trace-results-title">Найденные трейсы</h2>
        <span className="count-badge">{traces.length}</span>
      </div>
      {warnings.map((warning) => <div className="notice notice-warning" role="status" key={warning}>{warning}</div>)}
      {traces.length === 0 ? (
        <div className="empty-state">
          <strong>Совпадений нет</strong>
          <p>Проверьте значения атрибутов и временной диапазон.</p>
        </div>
      ) : (
        <div className="table-scroll">
          <table className="trace-table">
            <thead>
              <tr>
                <th scope="col">Начало (UTC)</th>
                <th scope="col">Корневой спан</th>
                <th scope="col">Сервисы</th>
                <th scope="col">Длительность</th>
                <th scope="col">Спаны</th>
                <th scope="col">Ошибки</th>
              </tr>
            </thead>
            <tbody>
              {traces.map((trace) => (
                <tr key={trace.traceId} className={trace.errorCount ? 'row-error' : undefined}>
                  <td className="nowrap">{formatInstant(trace.start)}</td>
                  <td>
                    <Link to={`/traces/${trace.traceId}`} className="trace-link">
                      <strong>{trace.rootSpanName ?? 'Корневой спан не получен'}</strong>
                      <code>{trace.traceId}</code>
                    </Link>
                    {!trace.rootSpanFound && <span className="badge badge-warning">частичный трейс</span>}
                    <span className="cell-secondary">{trace.rootServiceName ?? '—'}</span>
                  </td>
                  <td>{trace.serviceNames?.join(', ') || '—'}</td>
                  <td className="nowrap">{formatNanos(parseDuration(trace.duration))}</td>
                  <td>{trace.spanCount ?? 0}</td>
                  <td>{trace.errorCount ? <span className="error-count">{trace.errorCount}</span> : '0'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {loadingMore && <LoadingState>Загружаем следующую страницу…</LoadingState>}
      {hasNextPage && (
        <button type="button" className="button button-secondary load-more" disabled={loadingMore} onClick={onLoadMore}>
          Загрузить ещё
        </button>
      )}
    </section>
  );
}
