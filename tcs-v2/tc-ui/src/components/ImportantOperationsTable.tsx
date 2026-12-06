import { Link } from 'react-router-dom';
import type { BusinessOperationDefinitionView, ImportantOperationView } from '../api/client';
import { formatInstant } from '../utils/format';
import { LoadingState } from './ErrorNotice';

function operationLink(operation: ImportantOperationView, definitions: BusinessOperationDefinitionView[]): string | null {
  const value = operation.primaryValues?.[0];
  const key = definitions.find((definition) => definition.name === operation.definition)?.keys?.[0]?.key;
  if (!operation.definition || !value || !key) return null;
  return `/operations/${encodeURIComponent(operation.definition)}?${new URLSearchParams({ key, value })}`;
}

export function ImportantOperationsTable({ operations, definitions, hasNextPage, loadingMore, onLoadMore }: {
  operations: ImportantOperationView[];
  definitions: BusinessOperationDefinitionView[];
  hasNextPage: boolean;
  loadingMore: boolean;
  onLoadMore: () => void;
}) {
  if (!operations.length) return <div className="empty-state"><strong>Важные операции не найдены</strong><p>Измените период, определение или снимите фильтр ошибок.</p></div>;
  return (
    <>
      <div className="table-scroll">
        <table className="important-table">
          <caption className="sr-only">Важные операции и доступность сохранённых трейсов</caption>
          <thead><tr><th scope="col">Определение</th><th scope="col">Основные значения</th><th scope="col">Интервал</th><th scope="col">Доступно трейсов</th><th scope="col">Ошибки</th><th scope="col">Состояние</th></tr></thead>
          <tbody>
            {operations.map((operation) => {
              const link = operationLink(operation, definitions);
              return (
                <tr key={operation.id} className={operation.hasErrors ? 'row-error' : undefined}>
                  <td>{link ? <Link to={link}><strong>{operation.definition}</strong></Link> : <strong>{operation.definition}</strong>}</td>
                  <td>{operation.primaryValues?.join(', ')}</td>
                  <td>{formatInstant(operation.start)} — {formatInstant(operation.end)}</td>
                  <td>{operation.availableTraceCount ?? 0}</td>
                  <td><span className={operation.hasErrors ? 'error-text' : undefined}>Ошибочных трейсов: {operation.errorTraceCount ?? 0}</span></td>
                  <td><div className="tag-list"><span className="badge badge-important">Важный</span>{operation.partial && <span className="badge badge-warning">Частичная</span>}{operation.truncated && <span className="badge badge-warning">Обрезана</span>}</div></td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      {loadingMore && <LoadingState>Загружаем следующую страницу…</LoadingState>}
      {hasNextPage && <button className="button button-secondary load-more" type="button" disabled={loadingMore} onClick={onLoadMore}>Загрузить ещё важные операции</button>}
    </>
  );
}
