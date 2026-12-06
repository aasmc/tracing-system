import { useQuery } from '@tanstack/react-query';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { useApi } from '../api/client';
import { ErrorNotice, LoadingState } from '../components/ErrorNotice';
import { OperationHeader } from '../components/OperationHeader';
import { OperationSearchForm } from '../components/OperationSearchForm';
import { OperationTimeline } from '../components/OperationTimeline';

export function OperationPage() {
  const api = useApi();
  const { definition = '' } = useParams();
  const [searchParams] = useSearchParams();
  const key = searchParams.get('key') ?? '';
  const value = searchParams.get('value') ?? '';
  const enabled = Boolean(definition && key && value);
  const operationQuery = useQuery({
    queryKey: ['operation', definition, key, value],
    queryFn: () => {
      if (!enabled) throw new Error('Не заданы ключ и значение операции');
      return api.operation(definition, key, value);
    },
    enabled,
  });

  return (
    <div className="page-stack">
      <Link to="/search" className="back-link">← К поиску</Link>
      {!enabled ? (
        <>
          <header className="page-header">
            <p className="eyebrow">{definition}</p>
            <h1>Найти бизнес-операцию</h1>
            <p>Выберите связывающий ключ и укажите известное значение.</p>
          </header>
          <OperationSearchForm initialDefinition={definition} />
        </>
      ) : (
        <>
          {operationQuery.isPending && <LoadingState>Строим цепочку бизнес-операции…</LoadingState>}
          {operationQuery.error && <ErrorNotice error={operationQuery.error} title="Не удалось загрузить операцию" />}
          {operationQuery.data && (
            <>
              <OperationHeader operation={operationQuery.data} />
              <OperationTimeline operation={operationQuery.data} />
            </>
          )}
        </>
      )}
    </div>
  );
}
