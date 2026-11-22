import type { ErrorBody } from './types.js';

/** Base class of every error the client throws. */
export class LimitzzError extends Error {
  readonly status?: number;
  readonly reasons: string[];
  readonly decisionId?: string;
  readonly fieldErrors: [string, string][];
  readonly retryAfterSeconds?: number;

  constructor(message: string, init: { status?: number; body?: ErrorBody; retryAfterSeconds?: number; cause?: unknown } = {}) {
    super(message, init.cause !== undefined ? { cause: init.cause } : undefined);
    this.name = new.target.name;
    this.status = init.status;
    this.reasons = init.body?.reasons ?? [];
    this.decisionId = init.body?.decisionId;
    this.fieldErrors = readFieldErrors(init.body?.fieldErrors);
    this.retryAfterSeconds = init.retryAfterSeconds;
  }
}

/** 401: missing, unknown, expired or inactive API key. */
export class AuthenticationError extends LimitzzError {}
/** 403: the key lacks the Manage permission for this call (API_KEY_SCOPE). */
export class ScopeError extends LimitzzError {}
/** 403: the server calling Limitzz is not in the key's allowed server IPs. */
export class CallerNotAllowedError extends LimitzzError {}
/** 403: the key used up its daily or lifetime plan quota. */
export class QuotaExceededError extends LimitzzError {}
/** 403: the account reached its cap on projects or policies (POLICY_LIMIT_REACHED). */
export class LimitReachedError extends LimitzzError {}
/** 404: no such policy or project. */
export class NotFoundError extends LimitzzError {}
/** 409: a project or policy with that name or endpoint already exists. */
export class ConflictError extends LimitzzError {}
/** 400: the request was rejected; fieldErrors names the fields. */
export class ValidationError extends LimitzzError {}
/** 429 on management or auto-creation (e.g. POLICY_CREATION_THROTTLED); retryAfterSeconds says when to retry. */
export class ThrottledError extends LimitzzError {}
/** Limitzz could not be reached, timed out, or answered 5xx. */
export class NetworkError extends LimitzzError {}

/** Maps an error response to the matching error class. */
export function errorFromResponse(status: number, body: ErrorBody | undefined, retryAfterSeconds?: number): LimitzzError {
  const message = body?.message || `Limitzz answered HTTP ${status}`;
  const reasons = body?.reasons ?? [];
  const init = { status, body, retryAfterSeconds };
  if (status === 400) return new ValidationError(message, init);
  if (status === 401) return new AuthenticationError(message, init);
  if (status === 403) {
    if (reasons.includes('API_KEY_SCOPE') || /MANAGE scope/i.test(message)) return new ScopeError(message, init);
    if (reasons.includes('POLICY_LIMIT_REACHED') || body?.error === 'Limit Reached') return new LimitReachedError(message, init);
    if (reasons.includes('CALLER_IP_NOT_ALLOWED') || /calling ip/i.test(message)) return new CallerNotAllowedError(message, init);
    if (/quota/i.test(`${body?.error ?? ''} ${message}`)) return new QuotaExceededError(message, init);
    return new LimitzzError(message, init);
  }
  if (status === 404) return new NotFoundError(message, init);
  if (status === 409) return new ConflictError(message, init);
  if (status === 429) return new ThrottledError(message, init);
  if (status >= 500) return new NetworkError(message, init);
  return new LimitzzError(message, init);
}

function readFieldErrors(raw: unknown): [string, string][] {
  if (!Array.isArray(raw)) return [];
  return raw
    .map((entry): [string, string] | null => {
      if (Array.isArray(entry) && entry.length >= 2) return [String(entry[0]), String(entry[1])];
      if (entry && typeof entry === 'object') {
        const e = entry as Record<string, unknown>;
        const field = e.field ?? e.name;
        const msg = e.message ?? e.defaultMessage;
        if (field && msg) return [String(field), String(msg)];
      }
      return null;
    })
    .filter((e): e is [string, string] => e !== null);
}
