import { useQuery } from '@tanstack/react-query';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { useApi } from '../api/client';
import type { SpanView } from '../api/client';
import { BusinessOperationChips } from '../components/BusinessOperationChips';
import { ErrorNotice, LoadingState } from '../components/ErrorNotice';
import { SpanDetailsDrawer } from '../components/SpanDetailsDrawer';
import { TraceHeader } from '../components/TraceHeader';
import { Waterfall } from '../components/Waterfall';

export function TracePage() {
  const api = useApi();
  const { traceId = '' } = useParams();
  const [searchParams, setSearchParams] = useSearchParams();
  const selectedSpanId = searchParams.get('span');
  const traceQuery = useQuery({ queryKey: ['trace', traceId], queryFn: () => api.trace(traceId) });
  const operationsQuery = useQuery({
    queryKey: ['trace-operations', traceId],
    queryFn: () => api.traceOperations(traceId),
  });
  const selectedSpan = traceQuery.data?.spans?.find(
    (span): span is SpanView & { spanId: string } => span.spanId === selectedSpanId,
  ) ?? null;

  const closeDrawer = () => {
    const next = new URLSearchParams(searchParams);
    next.delete('span');
    setSearchParams(next, { replace: true });
  };

  return (
    <div className="page-stack trace-page">
      <Link to="/search" className="back-link">← К поиску</Link>
      {traceQuery.isPending && <LoadingState>Загружаем трейс…</LoadingState>}
      {traceQuery.error && <ErrorNotice error={traceQuery.error} title="Не удалось загрузить трейс" />}
      {traceQuery.data && (
        <>
          <TraceHeader trace={traceQuery.data} />
          {operationsQuery.isPending && <LoadingState>Загружаем бизнес-операции…</LoadingState>}
          {operationsQuery.error && <ErrorNotice error={operationsQuery.error} title="Не удалось загрузить бизнес-операции" />}
          {operationsQuery.data && <BusinessOperationChips operations={operationsQuery.data} />}
          <Waterfall
            trace={traceQuery.data}
            selectedSpanId={selectedSpanId}
            onSelect={(spanId) => setSearchParams({ span: spanId })}
          />
          <SpanDetailsDrawer span={selectedSpan} trace={traceQuery.data} onClose={closeDrawer} />
        </>
      )}
    </div>
  );
}
