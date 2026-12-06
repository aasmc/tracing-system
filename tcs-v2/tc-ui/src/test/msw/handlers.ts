import { http, HttpResponse } from 'msw';
import type { ProblemDetail } from '../../api/client';
import {
  createLoginScenario,
  definitionsFixture,
  emptyOperationFixture,
  emptySpanMatchesFixture,
  loginScenario,
  largeTraceFixture,
  problemFixtures,
} from './fixtures';
import type { LoginScenario } from './fixtures';
import { decodeTraceCursor, encodeTraceCursor } from './cursor';
import { analyticsHandlers } from './analytics';
import { importantHandlers, importantTraceFixture, successfulImportantTraceFixture } from './important';

const RETENTION_START = Date.parse('2026-11-28T08:10:00Z');

function problem(problemDetail: ProblemDetail) {
  return HttpResponse.json(problemDetail, {
    status: problemDetail.status ?? 500,
    headers: { 'Content-Type': 'application/problem+json' },
  });
}

function errorOverride(request: Request) {
  const authorization = request.headers.get('Authorization');
  if (authorization === 'Bearer forbidden') return problem(problemFixtures.forbidden);
  if (authorization === 'Bearer timeout') return problem(problemFixtures.queryTimeout);
  return null;
}

function isTraceId(value: string): boolean {
  return /^[0-9a-f]{32}$/i.test(value);
}

function isSpanId(value: string): boolean {
  return /^[0-9a-f]{16}$/i.test(value);
}

export function createHandlers(scenario: LoginScenario = loginScenario) {
  const traceById = new Map([
    ...scenario.traces,
    largeTraceFixture,
    importantTraceFixture,
    successfulImportantTraceFixture,
  ].map((trace) => [trace.traceId, trace]));

  return [
    ...analyticsHandlers,
    ...importantHandlers,
    http.get('*/api/v2/traces', ({ request }) => {
      const overridden = errorOverride(request);
      if (overridden) return overridden;
      const url = new URL(request.url);
      const criteria = [...url.searchParams.entries()]
        .filter(([key]) => key.startsWith('attr.') && key.length > 5)
        .map(([key, value]) => ({ key: key.slice(5), value }));
      const uniqueCriteria = [...new Map(criteria.map((item) => [`${item.key}\0${item.value}`, item])).values()];
      if (!uniqueCriteria.length) return problem(problemFixtures.noCriteria);
      if (uniqueCriteria.length > 8) return problem(problemFixtures.tooManyCriteria);
      if (uniqueCriteria.some((item) => item.key === 'tcs.test.timeout')) return problem(problemFixtures.queryTimeout);

      const fromValue = url.searchParams.get('from');
      const toValue = url.searchParams.get('to');
      const from = fromValue ? Date.parse(fromValue) : undefined;
      const to = toValue ? Date.parse(toValue) : undefined;
      if (from !== undefined && to !== undefined && from >= to) return problem(problemFixtures.invalidTimeRange);

      let matching = scenario.traces.filter((trace) => uniqueCriteria.every((criterion) =>
        trace.spans?.some((span) => span.attributes?.some((attribute) =>
          attribute.key === criterion.key && String(attribute.value) === criterion.value,
        )),
      ));
      if (from !== undefined) matching = matching.filter((trace) => Date.parse(trace.summary?.start ?? '') >= Math.max(from, RETENTION_START));
      if (to !== undefined) matching = matching.filter((trace) => Date.parse(trace.summary?.start ?? '') < to);
      matching.sort((a, b) => (b.traceId ?? '').localeCompare(a.traceId ?? ''));

      const cursor = url.searchParams.get('cursor');
      if (cursor !== null) {
        const decoded = decodeTraceCursor(cursor);
        const cursorIndex = decoded ? matching.findIndex((trace) => trace.traceId === decoded) : -1;
        if (cursorIndex < 0) return problem(problemFixtures.invalidCursor);
        matching = matching.slice(cursorIndex + 1);
      }

      const warnings: string[] = [];
      if (from !== undefined && from < RETENTION_START) {
        warnings.push('299 - "from clamped to the retention window start 2026-11-28T08:10:00Z"');
      }
      const requestedLimit = Number(url.searchParams.get('limit') ?? 20);
      const limit = Math.min(Math.max(Number.isFinite(requestedLimit) ? requestedLimit : 20, 1), 100);
      if (requestedLimit > 100) warnings.push('299 - "limit clamped to 100"');
      const traces = matching.slice(0, limit);
      const lastTraceId = traces.at(-1)?.traceId;
      const nextCursor = matching.length > limit && lastTraceId ? encodeTraceCursor(lastTraceId) : null;
      const headers = new Headers();
      warnings.forEach((warning) => headers.append('Warning', warning));
      return HttpResponse.json({ traces: traces.map((trace) => trace.summary), nextCursor }, { headers });
    }),

    http.get('*/api/v2/traces/:traceId', ({ request, params }) => {
      const overridden = errorOverride(request);
      if (overridden) return overridden;
      const traceId = String(params.traceId);
      if (!isTraceId(traceId)) return problem(problemFixtures.invalidTraceId);
      const trace = traceById.get(traceId.toLowerCase());
      return trace ? HttpResponse.json(trace) : problem(problemFixtures.traceNotFound);
    }),

    http.get('*/api/v2/traces/:traceId/business-operations', ({ request, params }) => {
      const overridden = errorOverride(request);
      if (overridden) return overridden;
      const traceId = String(params.traceId);
      if (!isTraceId(traceId)) return problem(problemFixtures.invalidTraceId);
      if (traceId.toLowerCase() === largeTraceFixture.traceId) return HttpResponse.json([]);
      return HttpResponse.json(traceById.has(traceId.toLowerCase()) ? [scenario.operation] : []);
    }),

    http.get('*/api/v2/spans/:spanId', ({ request, params }) => {
      const overridden = errorOverride(request);
      if (overridden) return overridden;
      const spanId = String(params.spanId);
      if (!isSpanId(spanId)) return problem(problemFixtures.invalidSpanId);
      if (spanId.toLowerCase() === scenario.spanMatches.spanId) return HttpResponse.json({ ...scenario.spanMatches, spanId });
      if (spanId.toLowerCase() === scenario.singleSpanMatches.spanId) return HttpResponse.json({ ...scenario.singleSpanMatches, spanId });
      return HttpResponse.json({ ...emptySpanMatchesFixture, spanId });
    }),

    http.get('*/api/v2/attribute-keys', ({ request }) => {
      return errorOverride(request) ?? HttpResponse.json([
        'auth.factor',
        'client_id',
        'idp.auth_session_id',
        'oauth.authorization_code',
        'user_id',
      ]);
    }),

    http.get('*/api/v2/business-operation-definitions', ({ request }) => {
      return errorOverride(request) ?? HttpResponse.json(definitionsFixture);
    }),

    http.get('*/api/v2/business-operations/:definition', ({ request, params }) => {
      const overridden = errorOverride(request);
      if (overridden) return overridden;
      const definition = String(params.definition);
      const configured = definitionsFixture.find((item) => item.name === definition);
      if (!configured) return problem(problemFixtures.unknownDefinition);
      const url = new URL(request.url);
      const key = url.searchParams.get('key') ?? '';
      const value = url.searchParams.get('value') ?? '';
      if (!configured.keys?.some((item) => item.key === key)) return problem(problemFixtures.keyNotInDefinition);
      if (definition !== scenario.operation.definition) {
        return HttpResponse.json({ ...emptyOperationFixture, definition, primaryValues: [value] });
      }
      const matches = scenario.operation.primaryValues?.includes(value) || scenario.operation.traces?.some((trace) =>
        trace.linkingValues?.some((item) => item.key === key && item.value === value),
      );
      if (value === 'ordinary-operation' || value === 'partial-ordinary' || value === 'important-nonpartial') {
        return HttpResponse.json({
          ...scenario.operation,
          primaryValues: [value],
          important: value === 'important-nonpartial',
          partial: value !== 'important-nonpartial' && value !== 'ordinary-operation',
        });
      }
      return HttpResponse.json(matches
        ? { ...scenario.operation, important: value === loginScenario.session, partial: value === loginScenario.session }
        : { ...emptyOperationFixture, important: false, primaryValues: [value] });
    }),
  ];
}

export const handlers = createHandlers();
export { createLoginScenario };
