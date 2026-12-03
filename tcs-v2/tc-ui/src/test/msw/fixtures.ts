import type {
  BusinessOperationDefinitionView,
  BusinessOperationView,
  ProblemDetail,
  SpanMatches,
  TraceSearchPage,
  TraceSummaryView,
  TraceView,
} from '../../api/client';
import { encodeTraceCursor } from './cursor';

export const SESSION_KEY = 'idp.auth_session_id';
export const CODE_KEY = 'oauth.authorization_code';
export const SHARED_SPAN_ID = '00f067aa0ba902b7';
export const SINGLE_SPAN_ID = 'b9c7c989f97918e1';

let nextScenario = 1;

function id(seed: number, branch: number, width: number): string {
  const prefix = seed.toString(16).padStart(8, '0');
  return `${prefix}${branch.toString(16).padStart(width - 8, '0')}`;
}

function summary(traceId: string, name: string, start: string, duration: string, services: string[], errors = 0): TraceSummaryView {
  return {
    traceId,
    rootServiceName: services[0],
    rootSpanName: name,
    rootSpanFound: true,
    start,
    duration,
    spanCount: 1,
    errorCount: errors,
    serviceNames: services,
  };
}

export interface LoginScenario {
  session: string;
  code: string;
  user: string;
  client: string;
  traces: TraceView[];
  operation: BusinessOperationView;
  spanMatches: SpanMatches;
  singleSpanMatches: SpanMatches;
}

export function createLoginScenario(sequence?: number): LoginScenario {
  const seed = sequence ?? nextScenario++;
  const t1 = id(seed, 1, 32);
  const t2 = id(seed, 2, 32);
  const t3 = id(seed, 3, 32);
  const s1 = id(seed, 1, 16);
  const s2 = SHARED_SPAN_ID;
  const s3 = id(seed, 3, 16);
  const session = `as-777-${seed}`;
  const code = `c0de5e1f-${seed}`;
  const user = `u-42-${seed}`;
  const client = `bookstore-${seed}`;
  const firstStart = '2026-11-28T09:15:02.130Z';
  const secondStart = '2026-11-28T09:15:30.912Z';
  const thirdStart = '2026-11-28T09:15:40.020Z';
  const firstSummary = summary(t1, 'POST /login', firstStart, 'PT0.412S', ['idp-gateway', 'idp-user-store']);
  const secondSummary = {
    ...summary(t2, 'POST /login/otp', secondStart, 'PT0.684S', ['idp-gateway', 'idp-auth-service'], 1),
    spanCount: 2,
  };
  const thirdSummary = summary(t3, 'POST /oauth/token', thirdStart, 'PT0.121S', ['idp-gateway', 'idp-token-service']);

  const firstTrace: TraceView = {
    traceId: t1,
    summary: firstSummary,
    spans: [{
      spanId: s1,
      parentSpanId: null,
      name: 'POST /login',
      kind: 'SERVER',
      serviceName: 'idp-gateway',
      start: firstStart,
      durationNanos: 412_000_000,
      statusCode: 'UNSET',
      statusMessage: null,
      attributes: [
        { key: SESSION_KEY, type: 'string', value: session },
        { key: 'user_id', type: 'string', value: user },
        { key: 'client_id', type: 'string', value: client },
      ],
      events: [],
      links: [],
      resource: `resource-${seed}-1`,
      scope: { name: 'io.micrometer.tracing', version: null },
      receivedAt: '2026-11-28T09:15:36.003Z',
    }],
    resources: {
      [`resource-${seed}-1`]: {
        schemaUrl: null,
        attributes: [{ key: 'service.name', type: 'string', value: 'idp-gateway' }],
      },
    },
    truncated: false,
  };

  const secondTrace: TraceView = {
    traceId: t2,
    summary: secondSummary,
    spans: [
      {
        spanId: SINGLE_SPAN_ID,
        parentSpanId: null,
        name: 'POST /login/otp',
        kind: 'SERVER',
        serviceName: 'idp-gateway',
        start: secondStart,
        durationNanos: 684_000_000,
        statusCode: 'UNSET',
        statusMessage: null,
        attributes: [
          { key: 'http.request.method', type: 'string', value: 'POST' },
          { key: 'http.response.status_code', type: 'int', value: '200' },
          { key: 'http.legacy', type: 'bool', value: false },
        ],
        events: [],
        links: [],
        resource: `resource-${seed}-gateway`,
        scope: { name: 'io.micrometer.tracing', version: null },
        receivedAt: '2026-11-28T09:15:36.003Z',
      },
      {
        spanId: s2,
        parentSpanId: SINGLE_SPAN_ID,
        name: 'SecondFactorService.verify',
        kind: 'INTERNAL',
        serviceName: 'idp-auth-service',
        start: '2026-11-28T09:15:30.950Z',
        durationNanos: 590_000_000,
        statusCode: 'ERROR',
        statusMessage: 'SMS rejected',
        attributes: [
          { key: 'user_id', type: 'string', value: user },
          { key: 'auth.factor', type: 'string', value: 'SMS' },
          { key: SESSION_KEY, type: 'string', value: session },
          { key: CODE_KEY, type: 'string', value: code },
          { key: 'test.retry_count', type: 'int', value: '2' },
          { key: 'test.empty', type: 'empty', value: null },
          { key: 'test.bytes', type: 'bytes', value: 'AQID' },
          { key: 'test.kvlist', type: 'kvlist', value: { attempt: '2', cached: true } },
          { key: 'test.array', type: 'array', value: ['one', 2, true] },
        ],
        events: [{
          name: 'exception',
          time: '2026-11-28T09:15:31.350Z',
          attributes: [{ key: 'exception.type', type: 'string', value: 'java.lang.IllegalStateException' }],
        }],
        links: [{
          traceId: t3,
          spanId: s3,
          traceState: 'congo=t61rcWkgMzE',
          attributes: [{ key: 'link.reason', type: 'string', value: 'retry' }],
        }],
        resource: `resource-${seed}-auth`,
        scope: { name: 'io.micrometer.tracing', version: '1.3.0' },
        receivedAt: '2026-11-28T09:15:31.600Z',
      },
    ],
    resources: {
      [`resource-${seed}-gateway`]: {
        schemaUrl: null,
        attributes: [
          { key: 'service.name', type: 'string', value: 'idp-gateway' },
          { key: 'host.name', type: 'string', value: 'gateway-h1' },
        ],
      },
      [`resource-${seed}-auth`]: {
        schemaUrl: 'https://opentelemetry.io/schemas/1.24.0',
        attributes: [
          { key: 'service.name', type: 'string', value: 'idp-auth-service' },
          { key: 'host.name', type: 'string', value: 'auth-h1' },
        ],
      },
    },
    truncated: false,
  };

  const thirdTrace: TraceView = {
    traceId: t3,
    summary: thirdSummary,
    spans: [{
      spanId: s3,
      parentSpanId: null,
      name: 'POST /oauth/token',
      kind: 'SERVER',
      serviceName: 'idp-gateway',
      start: thirdStart,
      durationNanos: 121_000_000,
      statusCode: 'UNSET',
      statusMessage: null,
      attributes: [
        { key: CODE_KEY, type: 'string', value: code },
        { key: 'client_id', type: 'string', value: client },
        { key: 'user_id', type: 'string', value: user },
      ],
      events: [],
      links: [],
      resource: `resource-${seed}-3`,
      scope: { name: 'io.micrometer.tracing', version: null },
      receivedAt: '2026-11-28T09:15:41.003Z',
    }],
    resources: {
      [`resource-${seed}-3`]: {
        schemaUrl: null,
        attributes: [{ key: 'service.name', type: 'string', value: 'idp-gateway' }],
      },
    },
    truncated: false,
  };

  const operation = {
    definition: 'idp.login',
    primaryValues: [session],
    start: firstStart,
    end: '2026-11-28T09:15:40.141Z',
    hasErrors: true,
    truncated: false,
    traces: [
      {
        summary: firstSummary,
        linkingValues: [{ key: SESSION_KEY, value: session, spanId: s1 }],
      },
      {
        summary: secondSummary,
        linkingValues: [
          { key: SESSION_KEY, value: session, spanId: s2 },
          { key: CODE_KEY, value: code, spanId: s2 },
        ],
      },
      {
        summary: thirdSummary,
        linkingValues: [{ key: CODE_KEY, value: code, spanId: s3 }],
      },
    ],
  };

  return {
    session,
    code,
    user,
    client,
    traces: [firstTrace, secondTrace, thirdTrace],
    operation,
    spanMatches: {
      spanId: s2,
      matches: [
        { traceId: t2, spanName: 'SecondFactorService.verify', serviceName: 'idp-auth-service', start: secondStart },
        { traceId: t1, spanName: 'RetrySecondFactor.verify', serviceName: 'idp-auth-replica', start: firstStart },
      ],
    },
    singleSpanMatches: {
      spanId: SINGLE_SPAN_ID,
      matches: [{ traceId: t2, spanName: 'POST /login/otp', serviceName: 'idp-gateway', start: secondStart }],
    },
  };
}

export const loginScenario = createLoginScenario(42);
export const traceFixtures = loginScenario.traces;
export const operationFixture = loginScenario.operation;
export const spanMatchesFixture = loginScenario.spanMatches;
export const singleSpanMatchFixture = loginScenario.singleSpanMatches;
export const emptySpanMatchesFixture: SpanMatches = { spanId: 'ffffffffffffffff', matches: [] };

export const attributeKeysFixture = [
  'auth.factor',
  'client_id',
  SESSION_KEY,
  CODE_KEY,
  'user_id',
];

export const definitionsFixture: BusinessOperationDefinitionView[] = [
  {
    name: 'idp.login',
    description: 'One end-user login at the IdP',
    keys: [
      { key: SESSION_KEY, seenInWindow: true },
      { key: CODE_KEY, seenInWindow: true },
    ],
  },
  {
    name: 'never.op',
    description: 'Definition without indexed values',
    keys: [{ key: 'tcs.test.never-indexed', seenInWindow: false }],
  },
];

export const emptyOperationFixture: BusinessOperationView = {
  ...operationFixture,
  primaryValues: ['nobody-carries-this'],
  start: null,
  end: null,
  hasErrors: false,
  traces: [],
};

export const truncatedOperationFixture: BusinessOperationView = {
  ...operationFixture,
  truncated: true,
};

export const truncatedTraceFixture: TraceView = {
  ...traceFixtures[1],
  truncated: true,
  spans: traceFixtures[1].spans?.slice(0, 1),
};

export const rootlessTraceFixture: TraceView = {
  ...traceFixtures[0],
  summary: { ...traceFixtures[0].summary, rootSpanFound: false },
};

export const largeTraceFixture: TraceView = {
  ...traceFixtures[1],
  traceId: '0000002a0000000000000000000000ff',
  summary: { ...traceFixtures[1].summary, traceId: '0000002a0000000000000000000000ff', spanCount: 41 },
  spans: [
    traceFixtures[1].spans![0],
    ...Array.from({ length: 40 }, (_, index) => ({
      ...traceFixtures[1].spans![1],
      spanId: `a${index.toString(16).padStart(15, '0')}`,
      parentSpanId: traceFixtures[1].spans![0].spanId,
      name: `child-${index}`,
    })),
  ],
};

export const searchFirstPageFixture: TraceSearchPage = {
  traces: [traceFixtures[2].summary, traceFixtures[1].summary].filter((item) => item !== undefined),
  nextCursor: encodeTraceCursor(traceFixtures[1].traceId!),
};
export const searchSecondPageFixture: TraceSearchPage = {
  traces: [traceFixtures[0].summary].filter((item) => item !== undefined),
  nextCursor: null,
};
export const emptySearchPageFixture: TraceSearchPage = { traces: [], nextCursor: null };

export const problemFixtures = {
  noCriteria: { type: 'about:blank', title: 'NO_CRITERIA', status: 400, detail: 'At least one attribute criterion is required', code: 'NO_CRITERIA' },
  tooManyCriteria: { type: 'about:blank', title: 'TOO_MANY_CRITERIA', status: 400, detail: 'Too many criteria', code: 'TOO_MANY_CRITERIA' },
  invalidTimeRange: { type: 'about:blank', title: 'INVALID_TIME_RANGE', status: 400, detail: 'from must be before to', code: 'INVALID_TIME_RANGE' },
  invalidCursor: { type: 'about:blank', title: 'INVALID_CURSOR', status: 400, detail: 'Invalid cursor', code: 'INVALID_CURSOR' },
  invalidTraceId: { type: 'about:blank', title: 'INVALID_TRACE_ID', status: 400, detail: 'Invalid trace id', code: 'INVALID_TRACE_ID' },
  invalidSpanId: { type: 'about:blank', title: 'INVALID_SPAN_ID', status: 400, detail: 'Invalid span id', code: 'INVALID_SPAN_ID' },
  traceNotFound: { type: 'about:blank', title: 'TRACE_NOT_FOUND', status: 404, detail: 'Not found within the retention window', code: 'TRACE_NOT_FOUND' },
  unknownDefinition: { type: 'about:blank', title: 'UNKNOWN_DEFINITION', status: 404, detail: 'Unknown definition', code: 'UNKNOWN_DEFINITION' },
  keyNotInDefinition: { type: 'about:blank', title: 'KEY_NOT_IN_DEFINITION', status: 400, detail: 'Key is not in definition', code: 'KEY_NOT_IN_DEFINITION' },
  forbidden: { type: 'about:blank', title: 'ACCESS_DENIED', status: 403, detail: 'Required scope is missing', code: 'ACCESS_DENIED' },
  queryTimeout: { type: 'about:blank', title: 'QUERY_TIMEOUT', status: 503, detail: 'Add another criterion or narrow the time range', code: 'QUERY_TIMEOUT' },
} satisfies Record<string, ProblemDetail>;
