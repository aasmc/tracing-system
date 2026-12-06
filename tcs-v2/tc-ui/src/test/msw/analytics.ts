import { http, HttpResponse } from 'msw';
import type {
  AnalyticsOptionsResponse,
  AnalyticsResponse,
  AnalyticsWidgetCreateRequest,
  AnalyticsWidgetResponse,
  AnalyticsWidgetResult,
  AnalyticsWidgetUpdateRequest,
  ImportantRuleCreateRequest,
  ImportantRuleResponse,
  ImportantRuleUpdateRequest,
  ProblemDetail,
} from '../../api/client';

export const analyticsOptionsFixture: AnalyticsOptionsResponse = {
  defaultWindow: 'PT1H',
  maxWindow: 'PT1H',
  windowPresets: ['PT1M', 'PT5M', 'PT15M', 'PT30M', 'PT1H'],
  importantDefaultWindow: 'PT24H',
  importantMaxWindow: 'PT168H',
  importantWindowPresets: ['PT5M', 'PT15M', 'PT1H', 'PT6H', 'PT24H'],
};

export const analyticsWidgetFixtures: AnalyticsWidgetResponse[] = [
  {
    id: '00000000-0000-4000-8000-000000000001',
    name: 'Статистика по client_id',
    metricType: 'TRACES',
    definitionName: null,
    groupByKey: 'client_id',
    position: 10,
    enabled: true,
    version: 1,
    createdAt: '2026-11-28T08:00:00Z',
    updatedAt: '2026-11-28T08:00:00Z',
    criteria: [],
  },
  {
    id: '00000000-0000-4000-8000-000000000002',
    name: 'Ошибки второго фактора',
    metricType: 'TRACES',
    definitionName: null,
    groupByKey: null,
    position: 20,
    enabled: true,
    version: 3,
    createdAt: '2026-11-28T08:00:00Z',
    updatedAt: '2026-11-28T08:02:00Z',
    criteria: [{ key: 'auth.factor', value: 'SMS' }],
  },
  {
    id: '00000000-0000-4000-8000-000000000003',
    name: 'Операции входа',
    metricType: 'OPERATIONS',
    definitionName: 'idp.login',
    groupByKey: null,
    position: 30,
    enabled: true,
    version: 1,
    createdAt: '2026-11-28T08:00:00Z',
    updatedAt: '2026-11-28T08:00:00Z',
    criteria: [{ key: 'idp.auth_session_id', value: 'as-777-42' }],
  },
];

const initialRules: ImportantRuleResponse[] = [{
  id: '00000000-0000-4000-8000-000000000010',
  name: 'Ошибки авторизации',
  retention: 'P7D',
  enabled: true,
  version: 2,
  createdAt: '2026-11-28T08:00:00Z',
  updatedAt: '2026-11-28T08:01:00Z',
  criteria: [{ key: 'auth.factor', value: 'SMS' }],
}];

const widgets = new Map<string, AnalyticsWidgetResponse>();
const rules = new Map<string, ImportantRuleResponse>();
let createdSequence = 100;
let analyticsSequence = 0;

export function resetAnalyticsModel() {
  widgets.clear();
  rules.clear();
  analyticsWidgetFixtures.forEach((widget) => widgets.set(widget.id!, structuredClone(widget)));
  initialRules.forEach((rule) => rules.set(rule.id!, structuredClone(rule)));
  createdSequence = 100;
  analyticsSequence = 0;
}
resetAnalyticsModel();

function problem(code: string, status: number, detail: string): ProblemDetail {
  return { type: 'about:blank', title: code, status, detail, code };
}

function problemResponse(code: string, status: number, detail: string) {
  return HttpResponse.json(problem(code, status, detail), {
    status,
    headers: { 'Content-Type': 'application/problem+json' },
  });
}

function mutationDenied(request: Request) {
  return request.headers.get('Authorization') === 'Bearer admin-token'
    ? null
    : problemResponse('ACCESS_DENIED', 403, 'The tcs.admin scope is required');
}

function nextId(): string {
  createdSequence += 1;
  return `00000000-0000-4000-8000-${String(createdSequence).padStart(12, '0')}`;
}

function resultForWidget(widget: AnalyticsWidgetResponse): AnalyticsWidgetResult {
  const base = {
    id: widget.id,
    name: widget.name,
    metricType: widget.metricType,
    definitionName: widget.definitionName,
    groupByKey: widget.groupByKey,
    groupsTruncated: false,
  };
  if (widget.groupByKey) {
    return {
      ...base,
      traceCount: null,
      operationCount: null,
      errorCount: null,
      groups: [
        { value: 'bookstore', count: 3, errorCount: 1 },
        { value: 'bookstore-web', count: 2, errorCount: 0 },
      ],
    };
  }
  return {
    ...base,
    traceCount: widget.metricType === 'TRACES' ? 4 : null,
    operationCount: widget.metricType === 'OPERATIONS' ? 2 : null,
    errorCount: 1,
    groups: [],
  };
}

export function createAnalyticsHandlers() {
  return [
    http.get('*/api/v2/analytics/options', () => HttpResponse.json(analyticsOptionsFixture)),

    http.get('*/api/v2/analytics', ({ request }) => {
      const window = new URL(request.url).searchParams.get('window') ?? analyticsOptionsFixture.defaultWindow!;
      analyticsSequence += 1;
      const to = new Date(Date.parse('2026-11-28T10:00:00Z') + analyticsSequence * 1000).toISOString();
      const from = new Date(Date.parse(to) - 60 * 60 * 1000).toISOString();
      const response: AnalyticsResponse = {
        window,
        from,
        to,
        dataAsOf: to,
        warnings: [],
        results: [...widgets.values()].filter((widget) => widget.enabled).map(resultForWidget),
      };
      return HttpResponse.json(response);
    }),

    http.get('*/api/v2/analytics/widgets', () => HttpResponse.json(
      [...widgets.values()].sort((a, b) => (a.position ?? 0) - (b.position ?? 0) || (a.id ?? '').localeCompare(b.id ?? '')),
    )),

    http.post('*/api/v2/analytics/widgets', async ({ request }) => {
      const denied = mutationDenied(request);
      if (denied) return denied;
      const body = await request.json() as AnalyticsWidgetCreateRequest;
      if (!body.name?.trim() || !body.metricType) {
        return problemResponse('INVALID_REQUEST_PARAMETER', 400, 'Invalid widget');
      }
      const now = '2026-11-28T10:01:00Z';
      const created: AnalyticsWidgetResponse = {
        ...body,
        id: nextId(),
        version: 1,
        createdAt: now,
        updatedAt: now,
        criteria: body.criteria ?? [],
      };
      widgets.set(created.id!, created);
      return HttpResponse.json(created, { status: 201 });
    }),

    http.put('*/api/v2/analytics/widgets/:id', async ({ request, params }) => {
      const denied = mutationDenied(request);
      if (denied) return denied;
      const current = widgets.get(String(params.id));
      if (!current) return problemResponse('WIDGET_NOT_FOUND', 404, 'Widget not found');
      const body = await request.json() as AnalyticsWidgetUpdateRequest;
      if (body.version !== current.version) {
        return problemResponse('SETTINGS_VERSION_CONFLICT', 409, `Current version is ${current.version}`);
      }
      const updated: AnalyticsWidgetResponse = {
        ...current,
        ...body,
        id: current.id,
        version: current.version! + 1,
        updatedAt: '2026-11-28T10:02:00Z',
        criteria: body.criteria ?? [],
      };
      widgets.set(updated.id!, updated);
      return HttpResponse.json(updated);
    }),

    http.delete('*/api/v2/analytics/widgets/:id', ({ request, params }) => {
      const denied = mutationDenied(request);
      if (denied) return denied;
      const current = widgets.get(String(params.id));
      if (!current) return problemResponse('WIDGET_NOT_FOUND', 404, 'Widget not found');
      const version = Number(new URL(request.url).searchParams.get('version'));
      if (version !== current.version) {
        return problemResponse('SETTINGS_VERSION_CONFLICT', 409, `Current version is ${current.version}`);
      }
      widgets.delete(current.id!);
      return new HttpResponse(null, { status: 204 });
    }),

    http.get('*/api/v2/important-rules', () => HttpResponse.json(
      [...rules.values()].sort((a, b) => (a.name ?? '').localeCompare(b.name ?? '') || (a.id ?? '').localeCompare(b.id ?? '')),
    )),

    http.post('*/api/v2/important-rules', async ({ request }) => {
      const denied = mutationDenied(request);
      if (denied) return denied;
      const body = await request.json() as ImportantRuleCreateRequest;
      if (!body.name?.trim() || !body.retention || !body.criteria?.length) {
        return problemResponse('INVALID_REQUEST_PARAMETER', 400, 'Invalid important rule');
      }
      const now = '2026-11-28T10:01:00Z';
      const created: ImportantRuleResponse = {
        ...body,
        id: nextId(),
        version: 1,
        createdAt: now,
        updatedAt: now,
        criteria: body.criteria ?? [],
      };
      rules.set(created.id!, created);
      return HttpResponse.json(created, { status: 201 });
    }),

    http.put('*/api/v2/important-rules/:id', async ({ request, params }) => {
      const denied = mutationDenied(request);
      if (denied) return denied;
      const current = rules.get(String(params.id));
      if (!current) return problemResponse('IMPORTANT_RULE_NOT_FOUND', 404, 'Rule not found');
      const body = await request.json() as ImportantRuleUpdateRequest;
      if (body.version !== current.version) {
        return problemResponse('SETTINGS_VERSION_CONFLICT', 409, `Current version is ${current.version}`);
      }
      const updated: ImportantRuleResponse = {
        ...current,
        ...body,
        id: current.id,
        version: current.version! + 1,
        updatedAt: '2026-11-28T10:02:00Z',
        criteria: body.criteria ?? [],
      };
      rules.set(updated.id!, updated);
      return HttpResponse.json(updated);
    }),

    http.delete('*/api/v2/important-rules/:id', ({ request, params }) => {
      const denied = mutationDenied(request);
      if (denied) return denied;
      const current = rules.get(String(params.id));
      if (!current) return problemResponse('IMPORTANT_RULE_NOT_FOUND', 404, 'Rule not found');
      const version = Number(new URL(request.url).searchParams.get('version'));
      if (version !== current.version) {
        return problemResponse('SETTINGS_VERSION_CONFLICT', 409, `Current version is ${current.version}`);
      }
      rules.delete(current.id!);
      return new HttpResponse(null, { status: 204 });
    }),

    http.get('*/api/v2/analytics/attribute-values', ({ request }) => {
      const url = new URL(request.url);
      const key = url.searchParams.get('key') ?? '';
      const prefix = url.searchParams.get('prefix') ?? '';
      const values: Record<string, string[]> = {
        client_id: ['bookstore', 'bookstore-web', 'other'],
        'auth.factor': ['SMS', 'OTP'],
        'idp.auth_session_id': ['as-777-42'],
        user_id: ['u-42-42'],
      };
      return HttpResponse.json((values[key] ?? []).filter((value) => value.startsWith(prefix)));
    }),
  ];
}

export const analyticsHandlers = createAnalyticsHandlers();
