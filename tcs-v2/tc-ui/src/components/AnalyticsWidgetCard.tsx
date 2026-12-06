import { Link } from 'react-router-dom';
import type { AnalyticsWidgetResponse, AnalyticsWidgetResult } from '../api/client';

function searchLink(result: AnalyticsWidgetResult, widget: AnalyticsWidgetResponse | undefined, from: string, to: string, groupValue?: string) {
  const params = new URLSearchParams({ from, to });
  widget?.criteria?.forEach((criterion) => {
    if (criterion.key && criterion.value !== undefined) params.append(`attr.${criterion.key}`, criterion.value);
  });
  if (groupValue !== undefined && result.groupByKey) params.append(`attr.${result.groupByKey}`, groupValue);
  return `/search?${params}`;
}

export function AnalyticsWidgetCard({ result, widget, metadataReady, from, to }: {
  result: AnalyticsWidgetResult;
  widget: AnalyticsWidgetResponse | undefined;
  metadataReady: boolean;
  from: string;
  to: string;
}) {
  const grouped = Boolean(result.groupByKey);
  const groups = (result.groups ?? []).slice(0, 20);
  const maximum = Math.max(1, ...groups.map((group) => group.count ?? 0));
  const filtersKnown = metadataReady && widget !== undefined;
  const criteria = filtersKnown ? widget.criteria?.map((criterion) => `${criterion.key} = ${criterion.value}`).join(' AND ') : undefined;
  const scalar = result.metricType === 'OPERATIONS' ? result.operationCount : result.traceCount;

  return (
    <article className="analytics-card" aria-labelledby={`widget-${result.id}`}>
      <div className="section-heading">
        <div>
          <p className="eyebrow">{result.metricType === 'OPERATIONS' ? 'Операции' : 'Трейсы'}</p>
          <h2 id={`widget-${result.id}`}>{result.name}</h2>
        </div>
        {result.definitionName && <code>{result.definitionName}</code>}
      </div>
      <p className="analytics-filter">
        {filtersKnown ? criteria || 'Все значения' : 'Фильтры неизвестны: нет актуальных метаданных'}{result.groupByKey ? ` · группировка: ${result.groupByKey}` : ''}
      </p>
      {grouped ? (
        <>
          {groups.length === 0 ? (
            <div className="empty-state"><strong>Нет данных за выбранный период</strong></div>
          ) : (
            <div className="table-scroll">
              <table className="analytics-table">
                <caption className="sr-only">Группировка «{result.name}» по {result.groupByKey}</caption>
                <thead><tr><th scope="col">Значение</th><th scope="col">Всего</th><th scope="col">Ошибки</th></tr></thead>
                <tbody>
                  {groups.map((group) => (
                    <tr key={group.value}>
                      <td>
                        {filtersKnown && result.metricType === 'TRACES' ? (
                          <Link to={searchLink(result, widget, from, to, group.value)}>{group.value}</Link>
                        ) : group.value}
                        <div className="group-meter" aria-hidden="true"><span style={{ width: `${(group.count ?? 0) / maximum * 100}%` }} /></div>
                      </td>
                      <td>{group.count ?? 0}</td>
                      <td className={group.errorCount ? 'error-text' : undefined}>{group.errorCount ?? 0}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          {result.groupsTruncated && <p className="notice notice-warning">Показаны первые 20 групп из большего числа значений.</p>}
        </>
      ) : (
        <>
          <div className="scalar-values">
            <div><strong>{scalar ?? 0}</strong><span>{result.metricType === 'OPERATIONS' ? 'операций' : 'трейсов'}</span></div>
            <div className={result.errorCount ? 'error-text' : undefined}><strong>{result.errorCount ?? 0}</strong><span>с ошибками</span></div>
          </div>
          {scalar === 0 && <p className="empty-copy">Нулевое значение за выбранный период.</p>}
          {filtersKnown && result.metricType === 'TRACES' && (
            <Link className="button button-secondary" to={searchLink(result, widget, from, to)}>Открыть отфильтрованный поиск</Link>
          )}
        </>
      )}
      {!filtersKnown && result.metricType === 'TRACES' && (
        <p className="field-hint" role="note">Переходы к поиску недоступны до успешной загрузки актуальных фильтров.</p>
      )}
    </article>
  );
}
