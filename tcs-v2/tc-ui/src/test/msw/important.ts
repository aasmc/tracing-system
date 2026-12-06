import { http, HttpResponse } from 'msw';
import type { ImportantOperationView, ImportantTraceStatsResponse, TraceView } from '../../api/client';
import { loginScenario, problemFixtures } from './fixtures';
import { decodeTraceCursor, encodeTraceCursor } from './cursor';

const matchedRule = { ruleId: '00000000-0000-4000-8000-000000000010', ruleName: 'Ошибки авторизации' };
const importantTraceId = '0000002a0000000000000000000000aa';
const successfulImportantTraceId = '0000002a0000000000000000000000bb';

export const importantTraceFixture: TraceView = {
  ...structuredClone(loginScenario.traces[1]),
  traceId: importantTraceId,
  summary: {
    ...loginScenario.traces[1].summary,
    traceId: importantTraceId,
    important: true,
    expiresAt: '2026-12-05T09:15:30.912Z',
    matchedRules: [matchedRule],
  },
};

export const successfulImportantTraceFixture: TraceView = {
  ...structuredClone(loginScenario.traces[0]),
  traceId: successfulImportantTraceId,
  summary: {
    ...loginScenario.traces[0].summary,
    traceId: successfulImportantTraceId,
    errorCount: 0,
    important: true,
    expiresAt: '2026-12-05T09:15:02.130Z',
    matchedRules: [matchedRule],
  },
};

export const importantStatsFixture: ImportantTraceStatsResponse = {
  total: 2,
  errors: 1,
  errorRate: 0.5,
  from: '2026-11-27T10:00:00Z',
  to: '2026-11-28T10:00:00Z',
  dataAsOf: '2026-11-28T10:00:00Z',
};

export const importantOperationFixtures: ImportantOperationView[] = [
  {
    id: '00000000-0000-4000-8000-000000000020',
    definition: 'idp.login',
    primaryValues: [loginScenario.session],
    start: '2026-11-28T09:15:02.130Z',
    end: '2026-11-28T09:15:40.141Z',
    hasErrors: true,
    errorTraceCount: 1,
    availableTraceCount: 2,
    important: true,
    partial: true,
    truncated: false,
  },
  {
    id: '00000000-0000-4000-8000-000000000021',
    definition: 'idp.login',
    primaryValues: ['successful-session'],
    start: '2026-11-28T09:30:00Z',
    end: '2026-11-28T09:30:01Z',
    hasErrors: false,
    errorTraceCount: 0,
    availableTraceCount: 1,
    important: true,
    partial: false,
    truncated: false,
  },
];

function timeout(request: Request) {
  return request.headers.get('Authorization') === 'Bearer timeout'
    ? HttpResponse.json(problemFixtures.queryTimeout, { status: 503 })
    : null;
}

function operationCursor(id: string): string {
  return btoa(id).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
}

export function createImportantHandlers() {
  const traces = [importantTraceFixture, successfulImportantTraceFixture];
  return [
    http.get('*/api/v2/important-traces/stats', ({ request }) => {
      const failed = timeout(request);
      if (failed) return failed;
      const params = new URL(request.url).searchParams;
      if (params.get('errorsOnly') === 'true') {
        return HttpResponse.json({ ...importantStatsFixture, total: 1, errors: 1, errorRate: 1 });
      }
      if (params.get('ruleId') && params.get('ruleId') !== matchedRule.ruleId) {
        return HttpResponse.json({ ...importantStatsFixture, total: 0, errors: 0, errorRate: 0 });
      }
      return HttpResponse.json(importantStatsFixture);
    }),

    http.get('*/api/v2/important-traces', ({ request }) => {
      const failed = timeout(request);
      if (failed) return failed;
      const url = new URL(request.url);
      const params = url.searchParams;
      let matching = traces.filter((trace) => params.get('errorsOnly') !== 'true' || (trace.summary?.errorCount ?? 0) > 0);
      if (params.get('ruleId') && params.get('ruleId') !== matchedRule.ruleId) matching = [];
      matching = matching.filter((trace) => [...params.keys()].filter((key) => key.startsWith('attr.')).every((key) => {
        const attributeKey = key.slice(5);
        return params.getAll(key).every((value) => trace.spans?.some((span) =>
          span.attributes?.some((attribute) => attribute.key === attributeKey && String(attribute.value) === value),
        ));
      }));
      const from = params.get('from');
      const to = params.get('to');
      if (from) matching = matching.filter((trace) => Date.parse(trace.summary?.start ?? '') >= Date.parse(from));
      if (to) matching = matching.filter((trace) => Date.parse(trace.summary?.start ?? '') < Date.parse(to));
      matching.sort((a, b) => (b.traceId ?? '').localeCompare(a.traceId ?? ''));
      const cursor = params.get('cursor');
      if (cursor) {
        const decoded = decodeTraceCursor(cursor);
        const index = decoded ? matching.findIndex((trace) => trace.traceId === decoded) : -1;
        if (index < 0) return HttpResponse.json(problemFixtures.invalidCursor, { status: 400 });
        matching = matching.slice(index + 1);
      }
      const limit = Math.min(Number(params.get('limit') ?? 20), 100);
      const page = matching.slice(0, limit);
      const lastId = page.at(-1)?.traceId;
      return HttpResponse.json({
        traces: page.map((trace) => trace.summary),
        nextCursor: matching.length > limit && lastId ? encodeTraceCursor(lastId) : null,
      });
    }),

    http.get('*/api/v2/important-operations', ({ request }) => {
      const failed = timeout(request);
      if (failed) return failed;
      const params = new URL(request.url).searchParams;
      let operations = importantOperationFixtures.filter((operation) =>
        (!params.get('definition') || operation.definition === params.get('definition')) &&
        (params.get('errorsOnly') !== 'true' || operation.hasErrors),
      );
      const from = params.get('from');
      const to = params.get('to');
      if (from) operations = operations.filter((operation) => operation.start && Date.parse(operation.start) >= Date.parse(from));
      if (to) operations = operations.filter((operation) => operation.start && Date.parse(operation.start) < Date.parse(to));
      const cursor = params.get('cursor');
      if (cursor) {
        try {
          const id = atob(cursor.replaceAll('-', '+').replaceAll('_', '/'));
          const index = operations.findIndex((operation) => operation.id === id);
          if (index < 0) return HttpResponse.json(problemFixtures.invalidCursor, { status: 400 });
          operations = operations.slice(index + 1);
        } catch {
          return HttpResponse.json(problemFixtures.invalidCursor, { status: 400 });
        }
      }
      const limit = Math.min(Number(params.get('limit') ?? 20), 100);
      const page = operations.slice(0, limit);
      const lastId = page.at(-1)?.id;
      return HttpResponse.json({
        operations: page,
        nextCursor: operations.length > limit && lastId ? operationCursor(lastId) : null,
      });
    }),
  ];
}

export const importantHandlers = createImportantHandlers();
