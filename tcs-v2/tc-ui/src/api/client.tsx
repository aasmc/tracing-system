import createClient from 'openapi-fetch';
import { createContext, useContext, useMemo } from 'react';
import type { ReactNode } from 'react';
import { useAuth } from '../auth/AuthProvider';
import { useRuntimeConfig } from '../config/runtime';
import type { RuntimeConfig } from '../config/runtime';
import type { components, paths } from './generated/tc-query-api';

export type TraceView = components['schemas']['TraceView'];
export type TraceSummaryView = components['schemas']['TraceSummaryView'];
export type SpanView = components['schemas']['SpanView'];
export type AttributeView = components['schemas']['AttributeView'];
export type SpanMatches = components['schemas']['SpanMatches'];
export type TraceSearchPage = components['schemas']['TraceSearchPage'];
export type BusinessOperationView = components['schemas']['BusinessOperationView'];
export type BusinessOperationDefinitionView = components['schemas']['BusinessOperationDefinitionView'];
export type ProblemDetail = components['schemas']['ProblemDetail'];
export type AnalyticsOptionsResponse = components['schemas']['AnalyticsOptionsResponse'];
export type AnalyticsResponse = components['schemas']['AnalyticsResponse'];
export type AnalyticsWidgetResult = components['schemas']['AnalyticsWidgetResult'];
export type AnalyticsWidgetResponse = components['schemas']['AnalyticsWidgetResponse'];
export type AnalyticsWidgetCreateRequest = components['schemas']['AnalyticsWidgetCreateRequest'];
export type AnalyticsWidgetUpdateRequest = components['schemas']['AnalyticsWidgetUpdateRequest'];
export type ImportantRuleResponse = components['schemas']['ImportantRuleResponse'];
export type ImportantRuleCreateRequest = components['schemas']['ImportantRuleCreateRequest'];
export type ImportantRuleUpdateRequest = components['schemas']['ImportantRuleUpdateRequest'];
export type ApiAttributeCriterion = components['schemas']['AttributeCriterion'];
export type ImportantTraceStatsResponse = components['schemas']['ImportantTraceStatsResponse'];
export type ImportantOperationView = components['schemas']['ImportantOperationView'];
export type ImportantOperationPage = components['schemas']['ImportantOperationPage'];

export interface AttributeCriterion {
  key: string;
  value: string;
}

export interface SearchRequest {
  criteria: readonly AttributeCriterion[];
  from?: string;
  to?: string;
  limit?: number;
  cursor?: string;
}

export interface SearchResult {
  page: TraceSearchPage;
  warnings: string[];
}

export interface ImportantTraceRequest extends SearchRequest {
  ruleId?: string;
  errorsOnly?: boolean;
}

export interface ImportantOperationRequest {
  definition?: string;
  errorsOnly?: boolean;
  from?: string;
  to?: string;
  limit?: number;
  cursor?: string;
}

type SearchQuery = NonNullable<paths['/api/v2/traces']['get']['parameters']['query']>;
type ApiResult<T> = { data?: T; error?: unknown; response: Response };

export class ApiError extends Error {
  readonly status: number;
  readonly problem?: ProblemDetail;

  constructor(status: number, problem?: ProblemDetail) {
    super(problem?.detail ?? problem?.title ?? `HTTP ${status}`);
    this.name = 'ApiError';
    this.status = status;
    this.problem = problem;
  }

  get code(): string | undefined {
    return this.problem?.code;
  }
}

function asProblem(value: unknown): ProblemDetail | undefined {
  return value && typeof value === 'object' ? value as ProblemDetail : undefined;
}

async function unwrap<T>(result: ApiResult<T>): Promise<T> {
  if (!result.response.ok || result.data === undefined) {
    throw new ApiError(result.response.status, asProblem(result.error));
  }
  return result.data;
}

function unwrapNoContent(result: ApiResult<never>): void {
  if (!result.response.ok) {
    throw new ApiError(result.response.status, asProblem(result.error));
  }
}

export function serializeSearchQuery(query: SearchQuery | undefined, criteria: readonly AttributeCriterion[]): string {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query ?? {})) {
    if (value !== undefined) params.set(key, String(value));
  }
  for (const criterion of criteria) {
    params.append(`attr.${criterion.key}`, criterion.value);
  }
  return params.toString();
}

export function createQueryApi(config: RuntimeConfig, getAccessToken: () => Promise<string | undefined>) {
  const client = createClient<paths>({ baseUrl: config.apiBaseUrl });
  client.use({
    async onRequest({ request }) {
      const token = await getAccessToken();
      if (token) request.headers.set('Authorization', `Bearer ${token}`);
      return request;
    },
  });

  return {
    async trace(traceId: string): Promise<TraceView> {
      return unwrap(await client.GET('/api/v2/traces/{traceId}', { params: { path: { traceId } } }));
    },
    async span(spanId: string): Promise<SpanMatches> {
      return unwrap(await client.GET('/api/v2/spans/{spanId}', { params: { path: { spanId } } }));
    },
    async traceOperations(traceId: string): Promise<BusinessOperationView[]> {
      return unwrap(await client.GET('/api/v2/traces/{traceId}/business-operations', {
        params: { path: { traceId } },
      }));
    },
    async attributeKeys(): Promise<string[]> {
      return unwrap(await client.GET('/api/v2/attribute-keys'));
    },
    async definitions(): Promise<BusinessOperationDefinitionView[]> {
      return unwrap(await client.GET('/api/v2/business-operation-definitions'));
    },
    async operation(definition: string, key: string, value: string): Promise<BusinessOperationView> {
      return unwrap(await client.GET('/api/v2/business-operations/{definition}', {
        params: { path: { definition }, query: { key, value } },
      }));
    },
    async analyticsOptions(): Promise<AnalyticsOptionsResponse> {
      return unwrap(await client.GET('/api/v2/analytics/options'));
    },
    async analytics(window: string): Promise<AnalyticsResponse> {
      return unwrap(await client.GET('/api/v2/analytics', { params: { query: { window } } }));
    },
    async widgets(): Promise<AnalyticsWidgetResponse[]> {
      return unwrap(await client.GET('/api/v2/analytics/widgets'));
    },
    async createWidget(body: AnalyticsWidgetCreateRequest): Promise<AnalyticsWidgetResponse> {
      return unwrap(await client.POST('/api/v2/analytics/widgets', { body }));
    },
    async updateWidget(id: string, body: AnalyticsWidgetUpdateRequest): Promise<AnalyticsWidgetResponse> {
      return unwrap(await client.PUT('/api/v2/analytics/widgets/{id}', { params: { path: { id } }, body }));
    },
    async deleteWidget(id: string, version: number): Promise<void> {
      unwrapNoContent(await client.DELETE('/api/v2/analytics/widgets/{id}', {
        params: { path: { id }, query: { version } },
      }));
    },
    async importantRules(): Promise<ImportantRuleResponse[]> {
      return unwrap(await client.GET('/api/v2/important-rules'));
    },
    async createImportantRule(body: ImportantRuleCreateRequest): Promise<ImportantRuleResponse> {
      return unwrap(await client.POST('/api/v2/important-rules', { body }));
    },
    async updateImportantRule(id: string, body: ImportantRuleUpdateRequest): Promise<ImportantRuleResponse> {
      return unwrap(await client.PUT('/api/v2/important-rules/{id}', { params: { path: { id } }, body }));
    },
    async deleteImportantRule(id: string, version: number): Promise<void> {
      unwrapNoContent(await client.DELETE('/api/v2/important-rules/{id}', {
        params: { path: { id }, query: { version } },
      }));
    },
    async attributeValues(key: string, prefix = ''): Promise<string[]> {
      return unwrap(await client.GET('/api/v2/analytics/attribute-values', {
        params: { query: { key, prefix, limit: 20 } },
      }));
    },
    async importantStats(request: { window: string; ruleId?: string; errorsOnly?: boolean }): Promise<ImportantTraceStatsResponse> {
      return unwrap(await client.GET('/api/v2/important-traces/stats', { params: { query: request } }));
    },
    async importantTraces(request: ImportantTraceRequest): Promise<TraceSearchPage> {
      const query = {
        from: request.from,
        to: request.to,
        limit: request.limit,
        cursor: request.cursor,
        ruleId: request.ruleId,
        errorsOnly: request.errorsOnly,
      };
      return unwrap(await client.GET('/api/v2/important-traces', {
        params: { query },
        querySerializer: (fixedQuery) => serializeSearchQuery(fixedQuery, request.criteria),
      }));
    },
    async importantOperations(request: ImportantOperationRequest): Promise<ImportantOperationPage> {
      return unwrap(await client.GET('/api/v2/important-operations', { params: { query: request } }));
    },
    async search(request: SearchRequest): Promise<SearchResult> {
      const query: SearchQuery = {
        from: request.from,
        to: request.to,
        limit: request.limit,
        cursor: request.cursor,
      };
      const result = await client.GET('/api/v2/traces', {
        params: { query },
        querySerializer: (fixedQuery) => serializeSearchQuery(fixedQuery, request.criteria),
      });
      const page = await unwrap(result);
      const warning = result.response.headers.get('warning');
      return { page, warnings: warning ? [warning] : [] };
    },
  };
}

export type QueryApi = ReturnType<typeof createQueryApi>;

const ApiContext = createContext<QueryApi | null>(null);

export function ApiProvider({ children }: { children: ReactNode }) {
  const config = useRuntimeConfig();
  const { userManager } = useAuth();
  const api = useMemo(() => createQueryApi(config, async () => {
    const current = await userManager.getUser();
    return current && !current.expired ? current.access_token : undefined;
  }), [config, userManager]);
  return <ApiContext.Provider value={api}>{children}</ApiContext.Provider>;
}

export function useApi(): QueryApi {
  const api = useContext(ApiContext);
  if (!api) throw new Error('ApiProvider отсутствует');
  return api;
}
