// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
// The console's only door to the gateway: the same protected API, the same bearer token, the same RBAC and audit as
// any other client (plan 9.1, 9.3). There is no console-only endpoint and no privileged path.

/**
 * Runtime config first (window.__CONSOLE_CONFIG__, from /console-config.js: served by the gateway when the console is
 * hosted same-origin, an empty stub in dev), then Vite env, then the local default. One build works everywhere.
 * An empty apiBase in the runtime config means same origin (relative URLs).
 */
export interface RuntimeConfig { oidcIssuer?: string; oidcClientId?: string; apiBase?: string }
export function runtimeConfig(): RuntimeConfig {
  return ((globalThis as { __CONSOLE_CONFIG__?: RuntimeConfig }).__CONSOLE_CONFIG__) ?? {};
}
export function resolveGatewayUrl(cfg: RuntimeConfig, env: Record<string, unknown> = import.meta.env ?? {}, origin = globalThis.location?.origin): string {
  if (typeof cfg.apiBase === 'string' && cfg.apiBase) return cfg.apiBase.replace(/\/$/, '');
  if (typeof cfg.oidcIssuer === 'string' && cfg.oidcIssuer && origin) return origin; // hosted by the gateway: same origin
  return (env.VITE_GATEWAY_URL as string | undefined) ?? 'http://localhost:8080';
}
export const GATEWAY_URL: string = resolveGatewayUrl(runtimeConfig());

/** A refusal from the gateway, kept in its own shape: a stable code, a message, and the ids a support ticket needs. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
    readonly correlationId?: string,
    readonly retryAfterSeconds?: number,
  ) {
    super(message);
    this.name = 'ApiError';
  }

  /** What a person should do next. The console never retries a write on its own. */
  get advice(): string {
    if (this.status === 401) return 'Your token is missing, expired or not trusted. Sign in again.';
    if (this.status === 403) return 'Your roles do not allow this action.';
    if (this.status === 404) return 'Not found for your tenant.';
    if (this.status === 409) return 'Someone changed this first. Reload and try again.';
    if (this.status === 429 || this.status === 503) {
      return this.retryAfterSeconds ? `Try again in ${this.retryAfterSeconds}s.` : 'Try again shortly.';
    }
    return '';
  }
}

/** Turns any non-2xx response into an {@link ApiError}, whatever its body looks like. */
export async function toApiError(res: Response): Promise<ApiError> {
  const retry = Number(res.headers.get('Retry-After') ?? '');
  let body: Record<string, unknown> = {};
  try {
    body = (await res.json()) as Record<string, unknown>;
  } catch {
    // A proxy page or an empty body: keep the status, invent nothing.
  }
  const code = typeof body.code === 'string' ? body.code : `HTTP_${res.status}`;
  const message = typeof body.message === 'string' ? body.message : res.statusText || 'Request failed';
  const correlationId = typeof body.correlationId === 'string' ? body.correlationId : undefined;
  return new ApiError(res.status, code, message, correlationId, Number.isFinite(retry) && retry > 0 ? retry : undefined);
}

export type Fetch = typeof fetch;

export class Api {
  constructor(
    private readonly token: string,
    private readonly base: string = GATEWAY_URL,
    private readonly fetchImpl: Fetch = (...a) => fetch(...a),
  ) {}

  async request<T>(method: string, path: string, body?: unknown, headers: Record<string, string> = {}): Promise<T> {
    const res = await this.fetchImpl(this.base + path, {
      method,
      headers: {
        Authorization: `Bearer ${this.token}`,
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
        ...headers,
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    if (!res.ok) throw await toApiError(res);
    if (res.status === 204) return undefined as T;
    return (await res.json()) as T;
  }

  get<T>(path: string) {
    return this.request<T>('GET', path);
  }

  /** The raw streaming response for the live feed; the caller reads and closes it. */
  async stream(path: string, signal: AbortSignal): Promise<Response> {
    const res = await this.fetchImpl(this.base + path, {
      headers: { Authorization: `Bearer ${this.token}`, Accept: 'text/event-stream' },
      signal,
    });
    if (!res.ok) throw await toApiError(res);
    return res;
  }
}

// ---- Shapes the console reads. Identifiers, enums and numbers; money is a decimal the gateway formats. ----

export interface Bucket {
  bucketStart: string;
  modelKey: string;
  status: string;
  calls: number;
  inputTokens: number;
  outputTokens: number;
  actualCostUsd: number | string;
  estimatedCalls: number;
}

export interface Rollup {
  tenantId: string;
  from: string;
  to: string;
  granularity: 'HOUR' | 'DAY';
  source: string;
  calls: number;
  actualCostUsd: number | string;
  buckets: Bucket[];
}

export interface LedgerRow {
  id: string;
  correlationId: string;
  taskClass: string;
  status: string;
  modelKey?: string | null;
  provider?: string | null;
  inputTokens?: number | null;
  outputTokens?: number | null;
  actualCostUsd?: number | string | null;
  executionCertainty: string;
  cacheTier?: string | null;
  fallback: boolean;
  gatewayLatencyMs: number;
  createdAt: string;
}

export interface LedgerPage {
  from: string;
  to: string;
  rows: LedgerRow[];
  nextCursor?: string | null;
}

export interface BudgetView {
  tenantId: string;
  tokenLimit?: number | null;
  costCeilingUsd?: number | string | null;
  windowSeconds: number;
  enforcement: 'HARD_STOP' | 'ALERT_ONLY';
  windowStart: string;
  resetsAt: string;
  settledTokens: number;
  settledCostUsd: number | string;
  reservedTokens: number;
  reservedCostUsd: number | string;
  availableTokens?: number | null;
  availableCostUsd?: number | string | null;
}

export interface PromptSummary {
  promptId: string;
  latestVersion: number;
  activeVersion?: number | null;
}

export interface VersionSummary {
  promptId: string;
  version: number;
  checksum: string;
  status: string;
  createdBy: string;
  createdAt: string;
  activatedAt?: string;
}

export interface EvalRun {
  runId: string;
  candidateVersion: number;
  candidateChecksum: string;
  datasetVersion: number;
  passed: number;
  failed: number;
  scorePct: number | string;
  thresholdPct: number | string;
  promotionAllowed: boolean;
  ranBy: string;
  ranAt: string;
}

export interface Promotion {
  promptId: string;
  activeVersion: number;
  previousVersion?: number | null;
  action: string;
  evalRunId?: string;
}

export const STATUSES = [
  'OK', 'FALLBACK_OK', 'CACHE_HIT_EXACT', 'CACHE_HIT_SEMANTIC', 'IDEMPOTENT_REPLAY', 'BUDGET_BLOCKED', 'RISK_BLOCKED', 'SENSITIVITY_BLOCKED',
  'NOT_SENT', 'RETRYABLE_FAILURE', 'PROVIDER_CONTRACT_FAILURE', 'UNKNOWN_OUTCOME', 'PARTIAL_STREAM', 'CACHE_DEGRADED',
  'GOVERNANCE_UNAVAILABLE',
] as const;
