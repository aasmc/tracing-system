import { useInfiniteQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useApi } from '../api/client';
import type { SearchRequest } from '../api/client';
import { AttributeCriteriaForm } from '../components/AttributeCriteriaForm';
import { ErrorNotice } from '../components/ErrorNotice';
import { IdSearchBox } from '../components/IdSearchBox';
import { OperationSearchForm } from '../components/OperationSearchForm';
import { TraceResultsTable } from '../components/TraceResultsTable';

type SearchFormRequest = Omit<SearchRequest, 'cursor'>;

export function SearchPage() {
  const api = useApi();
  const [searchParams] = useSearchParams();
  const [request, setRequest] = useState<SearchFormRequest | null>(() => {
    const criteria = [...searchParams.entries()]
      .filter(([key]) => key.startsWith('attr.'))
      .map(([key, value]) => ({ key: key.slice(5), value }));
    if (!criteria.length) return null;
    return {
      criteria,
      from: searchParams.get('from') ?? undefined,
      to: searchParams.get('to') ?? undefined,
      limit: Number(searchParams.get('limit') ?? 20),
    };
  });
  const search = useInfiniteQuery({
    queryKey: ['trace-search', request],
    queryFn: ({ pageParam }) => {
      if (!request) throw new Error('Параметры поиска не заданы');
      return api.search({ ...request, cursor: pageParam });
    },
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (lastPage) => lastPage.page.nextCursor ?? undefined,
    enabled: request !== null,
  });

  return (
    <div className="page-stack">
      <header className="page-header">
        <p className="eyebrow">Наблюдаемость · distributed tracing</p>
        <h1>Найдите цепочку вызовов</h1>
        <p>Перейдите по точному ID или сузьте поиск атрибутами и временем.</p>
      </header>
      <div className="search-layout">
        <IdSearchBox />
        <OperationSearchForm />
      </div>
      <AttributeCriteriaForm initialRequest={request} onSearch={setRequest} searching={search.isFetching && !search.isFetchingNextPage} />
      {search.error && <ErrorNotice error={search.error} title="Поиск не выполнен" />}
      {search.data && (
        <TraceResultsTable
          pages={search.data.pages}
          hasNextPage={search.hasNextPage}
          loadingMore={search.isFetchingNextPage}
          onLoadMore={() => void search.fetchNextPage()}
        />
      )}
    </div>
  );
}
