import {
  ConflictError,
  errorFromResponse,
  LimitzzError,
  NetworkError,
  QuotaExceededError,
  ScopeError,
} from './errors.js';
import { FeedbackQueue } from './feedback-queue.js';
import type {
  CheckContext,
  CheckResponseBody,
  CreatePolicyRequest,
  Decision,
  ErrorBody,
  FailMode,
  FeedbackReport,
  LimitzzClientOptions,
  Logger,
  PlanLimits,
  Policy,
  PolicyStatus,
  PolicyTemplate,
  Project,
  ProjectRef,
  UpdatePolicyRequest,
} from './types.js';

const DEFAULT_BASE_URL = 'https://limitzz.duckdns.org';
const MAX_MANAGEMENT_RETRIES = 2;

interface Page<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
}

interface RequestOptions {
  method?: string;
  body?: unknown;
  timeoutMs: number;
  /** Safe to repeat: retried on network errors, 429 and 503 (honouring Retry-After). */
  idempotent?: boolean;
}

interface RawResponse<T> {
  status: number;
  headers: Headers;
  body: T | undefined;
}

/**
 * Limitzz client for Node.js 18+.
 *
 *   const limitzz = new LimitzzClient({ apiKey, project: 'checkout-service', createIfNotExist: true });
 *   const decision = await limitzz.check('/orders/{id}', { clientIp, userId, path: req.path });
 *   if (!decision.allowed) return res.status(429).set('Retry-After', String(decision.retryAfterSeconds)).end();
 *   limitzz.feedback(decision.decisionId, { statusCode: 200 });
 *
 * check() never throws for availability problems (timeout, outage, plan quota): it answers from failMode and marks
 * the decision degraded. It throws for configuration problems (bad key, missing permission, unknown policy without
 * createIfNotExist, invalid template), which a retry would not fix.
 */
export class LimitzzClient {
  readonly projects: ProjectsApi;
  readonly policies: PoliciesApi;

  private readonly apiKey: string;
  private readonly baseUrl: string;
  private readonly failMode: FailMode;
  private readonly timeoutMs: number;
  private readonly managementTimeoutMs: number;
  private readonly createIfNotExist: boolean;
  private readonly defaultPolicy?: PolicyTemplate;
  private readonly fetchImpl: typeof fetch;
  private readonly logger: Logger;
  private readonly feedbackQueue: FeedbackQueue;
  private readonly project?: ProjectRef;

  private projectId?: string;
  private projectResolution?: Promise<void>;
  private readonly warned = new Set<string>();

  constructor(options: LimitzzClientOptions) {
    if (!options?.apiKey) {
      throw new LimitzzError('LimitzzClient needs an apiKey');
    }
    this.apiKey = options.apiKey;
    this.baseUrl = (options.baseUrl ?? DEFAULT_BASE_URL).replace(/\/+$/, '');
    this.failMode = options.failMode ?? 'open';
    this.timeoutMs = options.timeoutMs ?? 300;
    this.managementTimeoutMs = options.managementTimeoutMs ?? 5000;
    this.createIfNotExist = options.createIfNotExist ?? false;
    this.defaultPolicy = options.defaultPolicy;
    this.project = options.project;
    this.fetchImpl = options.fetch ?? globalThis.fetch;
    if (typeof this.fetchImpl !== 'function') {
      throw new LimitzzError('No fetch implementation available: use Node 18+ or pass options.fetch');
    }
    this.logger = options.logger ?? { warn: (m) => console.warn(m) };
    if (typeof options.project === 'object' && 'id' in options.project) {
      this.projectId = options.project.id;
    }
    this.feedbackQueue = new FeedbackQueue(
      (body) => this.request<unknown>('/v1/feedback', { method: 'POST', body, timeoutMs: this.managementTimeoutMs }).then(() => undefined),
      options.feedbackQueueSize ?? 1000,
      (message) => this.warnOnce('feedback', message),
    );
    this.projects = new ProjectsApi(this);
    this.policies = new PoliciesApi(this);
  }

  /**
   * Asks Limitzz whether a request to `endpoint` may proceed. `endpoint` is the policy's endpoint: use the route
   * template (/orders/{id}), never the raw path, especially with createIfNotExist (each endpoint becomes a policy).
   */
  async check(endpoint: string, context: CheckContext = {}): Promise<Decision> {
    await this.resolveProject();
    const create = context.createIfNotExist ?? this.createIfNotExist;
    const body: Record<string, unknown> = {
      endpoint,
      clientIp: context.clientIp,
      userId: context.userId,
      path: context.path,
      deviceFingerprint: context.deviceFingerprint,
      customHeaders: context.customHeaders,
    };
    if (this.projectId) {
      body.projectId = this.projectId;
    } else if (this.projectName()) {
      body.projectName = this.projectName();
    }
    if (create) {
      body.createIfNotExist = true;
      const template = context.policy ?? this.defaultPolicy;
      if (template) body.policy = template;
    }

    let response: RawResponse<CheckResponseBody | ErrorBody>;
    try {
      response = await this.send<CheckResponseBody | ErrorBody>('/v1/check', { method: 'POST', body, timeoutMs: this.timeoutMs });
    } catch (error) {
      return this.degraded(error as Error);
    }
    const { status, headers } = response;

    if (status === 200 || (status === 429 && isDecision(response.body))) {
      const decision = toDecision(response.body as CheckResponseBody, headers);
      if (decision.projectId && !this.projectId && this.projectName()) {
        this.projectId = decision.projectId; // learned from the first answer; later checks skip the name lookup
      }
      if (headers.get('X-Limitzz-Policy-Template') === 'ignored') {
        this.warnOnce(`drift:${endpoint}`, `Limitzz: the policy for ${endpoint} already exists with other settings; `
          + 'your template was ignored (edit the policy in Policy Studio to change it).');
      }
      return decision;
    }
    const error = errorFromResponse(status, response.body as ErrorBody | undefined, retryAfter(headers));
    if (error instanceof QuotaExceededError || error instanceof NetworkError) {
      // About Limitzz, not your end user: answer from failMode
      this.warnOnce(`degraded:${error.name}`, `Limitzz: ${error.message} (answering from failMode '${this.failMode}')`);
      return this.degraded(error);
    }
    throw error;
  }

  /**
   * Reports what happened to an allowed request (fire and forget). Login routes: outcome SUCCESS / FAILURE;
   * any route: statusCode (404s feed enumeration detection). Each decision can be reported once, within 5 minutes.
   */
  feedback(decisionId: string | undefined, report: FeedbackReport): void {
    if (!decisionId || (!report.outcome && report.statusCode === undefined)) return;
    this.feedbackQueue.push({ decisionId, ...report });
  }

  /** Plan limits of the hosted service (public). */
  async limits(): Promise<PlanLimits> {
    return this.call<PlanLimits>('/limits', { timeoutMs: this.managementTimeoutMs, idempotent: true });
  }

  /** Waits for queued outcome reports (call before shutdown). */
  async flush(): Promise<void> {
    await this.feedbackQueue.flush();
  }

  async close(): Promise<void> {
    await this.flush();
  }

  /** The project id in use (after the first check or ensure), if any. */
  currentProjectId(): string | undefined {
    return this.projectId;
  }

  // -------------------------------------------------------------------------------------------------------------

  /** @internal */
  async call<T>(path: string, options: RequestOptions): Promise<T> {
    const response = await this.request<T>(path, options);
    return response.body as T;
  }

  /** @internal sends with retries for idempotent calls; throws typed errors for any non-2xx */
  async request<T>(path: string, options: RequestOptions): Promise<RawResponse<T>> {
    let attempt = 0;
    for (;;) {
      let response: RawResponse<T | ErrorBody>;
      try {
        response = await this.send<T | ErrorBody>(path, options);
      } catch (error) {
        if (options.idempotent && attempt < MAX_MANAGEMENT_RETRIES) {
          await sleep(backoffMs(attempt++));
          continue;
        }
        throw error;
      }
      if (response.status >= 200 && response.status < 300) {
        return response as RawResponse<T>;
      }
      const wait = retryAfter(response.headers);
      if (options.idempotent && (response.status === 429 || response.status === 503) && attempt < MAX_MANAGEMENT_RETRIES) {
        await sleep(wait !== undefined ? Math.min(wait, 30) * 1000 : backoffMs(attempt));
        attempt++;
        continue;
      }
      throw errorFromResponse(response.status, response.body as ErrorBody | undefined, wait);
    }
  }

  private async send<T>(path: string, options: RequestOptions): Promise<RawResponse<T>> {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), options.timeoutMs);
    try {
      const response = await this.fetchImpl(`${this.baseUrl}${path}`, {
        method: options.method ?? 'GET',
        headers: {
          'X-API-Key': this.apiKey,
          Accept: 'application/json',
          ...(options.body !== undefined ? { 'Content-Type': 'application/json' } : {}),
        },
        body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
        signal: controller.signal,
      });
      const text = await response.text();
      let body: T | undefined;
      if (text) {
        try {
          body = JSON.parse(text) as T;
        } catch {
          body = undefined; // not JSON (proxy error page): status decides
        }
      }
      return { status: response.status, headers: response.headers, body };
    } catch (error) {
      const timedOut = (error as Error)?.name === 'AbortError';
      throw new NetworkError(timedOut ? `Limitzz did not answer within ${options.timeoutMs} ms` : `Limitzz unreachable: ${(error as Error)?.message}`,
        { cause: error });
    } finally {
      clearTimeout(timer);
    }
  }

  private degraded(error: Error): Decision {
    const allowed = this.failMode === 'open';
    return {
      allowed,
      remaining: allowed ? 1 : 0,
      retryAfterSeconds: allowed ? undefined : 5,
      reasons: [],
      created: false,
      degraded: true,
      error,
    };
  }

  private projectName(): string | undefined {
    if (typeof this.project === 'string') return this.project;
    if (this.project && typeof this.project === 'object' && 'name' in this.project) return this.project.name;
    return undefined;
  }

  /**
   * Resolves a project name to its id once (PUT /projects/by-name, needs Manage). Without Manage the name is
   * sent with each check instead. A failure is not cached: the next check tries again.
   */
  private resolveProject(): Promise<void> {
    const name = this.projectName();
    if (this.projectId || !name) return Promise.resolve();
    if (!this.projectResolution) {
      this.projectResolution = this.projects.ensure(name)
        .then((project) => {
          this.projectId = project.id;
        })
        .catch((error) => {
          if (error instanceof ScopeError) {
            this.warnOnce('project-scope', `Limitzz: the API key cannot create projects; checks will look up project '${name}' by name`);
            return; // keep sending projectName; do not retry ensure
          }
          this.projectResolution = undefined; // try again on a later call
          this.warnOnce('project-resolve', `Limitzz: could not resolve project '${name}': ${error.message}`);
        });
    }
    return this.projectResolution;
  }

  /** @internal */
  warnOnce(key: string, message: string): void {
    if (this.warned.has(key)) return;
    this.warned.add(key);
    this.logger.warn(message);
  }

  /** @internal */
  get managementTimeout(): number {
    return this.managementTimeoutMs;
  }

  /** @internal the configured project id, resolving a name if needed */
  async requireProjectId(explicit?: string): Promise<string> {
    if (explicit) return explicit;
    await this.resolveProject();
    if (!this.projectId) {
      throw new LimitzzError('No project: pass projectId, or configure `project` on the client with a Manage key');
    }
    return this.projectId;
  }
}

/** Projects of the key's account (needs the Manage permission). */
export class ProjectsApi {
  constructor(private readonly client: LimitzzClient) {}

  /** Returns the project with this name, creating it if needed (idempotent, safe to call at every start-up). */
  ensure(name: string): Promise<Project> {
    return this.client.call<Project>(`/projects/by-name/${encodeURIComponent(name)}`, {
      method: 'PUT', timeoutMs: this.client.managementTimeout, idempotent: true,
    });
  }

  create(name: string): Promise<Project> {
    return this.client.call<Project>('/projects', { method: 'POST', body: { name }, timeoutMs: this.client.managementTimeout });
  }

  get(projectId: string): Promise<Project> {
    return this.client.call<Project>(`/projects/${projectId}`, { timeoutMs: this.client.managementTimeout, idempotent: true });
  }

  list(params: { page?: number; size?: number; status?: string; name?: string } = {}): Promise<Page<Project>> {
    return this.client.call<Page<Project>>(`/projects${query(params)}`, { timeoutMs: this.client.managementTimeout, idempotent: true });
  }

  update(projectId: string, name: string): Promise<Project> {
    return this.client.call<Project>(`/projects/${projectId}`, {
      method: 'PUT', body: { name }, timeoutMs: this.client.managementTimeout, idempotent: true,
    });
  }
}

/** Policies of the key's account (needs the Manage permission). */
export class PoliciesApi {
  constructor(private readonly client: LimitzzClient) {}

  /** Creates a policy in a project (default: the client's project). */
  async create(policy: CreatePolicyRequest, projectId?: string): Promise<Policy> {
    const id = await this.client.requireProjectId(projectId);
    return this.client.call<Policy>(`/projects/${id}/policies`, { method: 'POST', body: policy, timeoutMs: this.client.managementTimeout });
  }

  get(policyId: string): Promise<Policy> {
    return this.client.call<Policy>(`/policies/${policyId}`, { timeoutMs: this.client.managementTimeout, idempotent: true });
  }

  /** Policies of a project (default: the client's project). */
  async list(params: { projectId?: string; page?: number; size?: number; status?: PolicyStatus; endpoint?: string } = {}): Promise<Page<Policy>> {
    const { projectId, ...rest } = params;
    const id = await this.client.requireProjectId(projectId);
    return this.client.call<Page<Policy>>(`/projects/${id}/policies${query(rest)}`, { timeoutMs: this.client.managementTimeout, idempotent: true });
  }

  update(policyId: string, policy: UpdatePolicyRequest): Promise<Policy> {
    return this.client.call<Policy>(`/policies/${policyId}`, {
      method: 'PUT', body: policy, timeoutMs: this.client.managementTimeout, idempotent: true,
    });
  }

  setStatus(policyId: string, status: Exclude<PolicyStatus, 'TERMINATED'>): Promise<Policy> {
    return this.client.call<Policy>(`/policies/${policyId}/status${query({ status })}`, {
      method: 'PATCH', timeoutMs: this.client.managementTimeout, idempotent: true,
    });
  }

  /**
   * Declares a policy in code: returns the policy for `endpoint` in the project, creating it from `template` if
   * there is none. An existing policy is never changed (`templateIgnored` says whether it differs).
   */
  async ensure(endpoint: string, template: PolicyTemplate, options: { projectId?: string; name?: string } = {})
    : Promise<{ policy: Policy; created: boolean; templateIgnored: boolean }> {
    const projectId = await this.client.requireProjectId(options.projectId);
    const existing = await this.findByEndpoint(projectId, endpoint);
    if (existing) {
      return { policy: existing, created: false, templateIgnored: differs(template, existing) };
    }
    try {
      const policy = await this.create({ name: options.name ?? `sdk: ${endpoint}`.slice(0, 150), endpoint, ...template } as CreatePolicyRequest, projectId);
      return { policy, created: true, templateIgnored: false };
    } catch (error) {
      if (error instanceof ConflictError) {
        const winner = await this.findByEndpoint(projectId, endpoint);
        if (winner) return { policy: winner, created: false, templateIgnored: differs(template, winner) };
      }
      throw error;
    }
  }

  private async findByEndpoint(projectId: string, endpoint: string): Promise<Policy | undefined> {
    for (let page = 0; page < 50; page++) {
      const result = await this.list({ projectId, endpoint, page, size: 100 });
      const match = result.content.find((p) => p.endpoint === endpoint && p.status !== 'TERMINATED');
      if (match || page + 1 >= result.totalPages) return match;
    }
    return undefined;
  }
}

// ---------------------------------------------------------------------------------------------------------------

function isDecision(body: unknown): body is CheckResponseBody {
  return !!body && typeof body === 'object' && 'allowed' in (body as object);
}

function toDecision(body: CheckResponseBody, headers: Headers): Decision {
  const reasons = Array.isArray(body.reasons) ? body.reasons : [];
  const num = (name: string) => {
    const v = headers.get(name);
    return v !== null && /^\d+$/.test(v) ? Number(v) : undefined;
  };
  return {
    allowed: Boolean(body.allowed),
    remaining: num('X-RateLimit-Remaining') ?? body.remaining ?? 0,
    limit: num('X-RateLimit-Limit'),
    resetSeconds: num('X-RateLimit-Reset'),
    retryAfterSeconds: retryAfter(headers),
    decisionId: body.decisionId,
    reasons,
    policyId: body.policyId,
    projectId: body.projectId,
    created: reasons.includes('POLICY_CREATED'),
    degraded: headers.get('X-RateLimit-Degraded') === 'true',
  };
}

function retryAfter(headers: Headers): number | undefined {
  const v = headers.get('Retry-After');
  return v !== null && /^\d+$/.test(v.trim()) ? Number(v) : undefined;
}

function differs(template: PolicyTemplate, policy: Policy): boolean {
  return template.algorithmType !== policy.algorithmType
    || template.failMode !== policy.failMode
    || canonical(template.algorithmConfig) !== canonical(policy.algorithmConfig)
    || canonical(template.keyStrategy) !== canonical(policy.keyStrategy);
}

function canonical(value: unknown): string {
  if (value === null || typeof value !== 'object') return JSON.stringify(value ?? null);
  if (Array.isArray(value)) return `[${value.map(canonical).join(',')}]`;
  const entries = Object.entries(value as Record<string, unknown>).filter(([, v]) => v !== undefined && v !== null)
    .sort(([a], [b]) => a.localeCompare(b));
  return `{${entries.map(([k, v]) => `${JSON.stringify(k)}:${canonical(v)}`).join(',')}}`;
}

function query(params: Record<string, unknown>): string {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') q.set(k, String(v));
  }
  const s = q.toString();
  return s ? `?${s}` : '';
}

function backoffMs(attempt: number): number {
  return Math.min(2000, 200 * 2 ** attempt) + Math.floor(Math.random() * 100);
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}
