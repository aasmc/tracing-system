import { Link } from 'react-router-dom';
import type { TraceSummaryView } from '../api/client';
import { formatInstant } from '../utils/format';
import { LoadingState } from './ErrorNotice';

export function ImportantTracesTable({ traces, hasNextPage, loadingMore, onLoadMore }: {
  traces: TraceSummaryView[];
  hasNextPage: boolean;
  loadingMore: boolean;
  onLoadMore: () => void;
}) {
  if (!traces.length) return <div className="empty-state"><strong>Важные трейсы не найдены</strong><p>Измените период или снимите фильтры.</p></div>;
  return (
    <>
      <div className="table-scroll">
        <table className="important-table">
          <caption className="sr-only">Важные трейсы с правилами и сроком хранения</caption>
          <thead><tr><th scope="col">Начало</th><th scope="col">Корневой спан</th><th scope="col">Правила</th><th scope="col">Спаны</th><th scope="col">Ошибки</th><th scope="col">Хранится до</th></tr></thead>
          <tbody>
            {traces.map((trace) => (
              <tr key={trace.traceId} className={trace.errorCount ? 'row-error' : undefined}>
                <td>{formatInstant(trace.start)}</td>
                <td><Link to={`/traces/${trace.traceId}`}><strong>{trace.rootSpanName}</strong></Link><span className="cell-secondary">{trace.rootServiceName}</span><span className="badge badge-important">Важный</span></td>
                <td><div className="tag-list">{trace.matchedRules?.map((rule) => <span className="tag" key={rule.ruleId}>{rule.ruleName}</span>)}</div></td>
                <td>{trace.spanCount ?? 0}</td>
                <td><span className={trace.errorCount ? 'error-text' : undefined}>Ошибок: {trace.errorCount ?? 0}</span></td>
                <td>{formatInstant(trace.expiresAt)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {loadingMore && <LoadingState>Загружаем следующую страницу…</LoadingState>}
      {hasNextPage && <button className="button button-secondary load-more" type="button" disabled={loadingMore} onClick={onLoadMore}>Загрузить ещё важные трейсы</button>}
    </>
  );
}
