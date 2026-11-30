import type { components } from './generated/openapi.js';

type Schemas = components['schemas'];

/** Wire models, generated from the server's OpenAPI spec (shared/openapi.yaml). */
export type CheckResponseBody = Schemas['RateLimitCheckResponse'];
export type Project = Schemas['ProjectResponse'];
export type Policy = Schemas['PolicyResponse'];
export type PolicyTemplate = Schemas['PolicyTemplate'];
export type CreatePolicyRequest = Schemas['CreatePolicyRequest'];
export type UpdatePolicyRequest = Schemas['UpdatePolicyRequest'];
export type PlanLimits = Schemas['PlanLimitsResponse'];
export type FeedbackResponse = Schemas['FeedbackResponse'];
export type ErrorBody = Schemas['ExceptionResponseDTO'] & { reasons?: string[]; decisionId?: string };
export type PolicyStatus = NonNullable<Policy['status']>;

/** Reason codes known to this SDK version. The server adds codes over time: treat any other string generically. */
export const KNOWN_REASONS = [
  'RATE_LIMIT_EXCEEDED', 'SENSITIVE_ROUTE_GUARD', 'QUOTA_DAILY_EXCEEDED', 'QUOTA_LIFETIME_EXCEEDED',
  'API_KEY_MISSING', 'API_KEY_INVALID', 'CALLER_IP_NOT_ALLOWED', 'INVALID_REQUEST', 'POLICY_NOT_FOUND',
  'POLICY_AMBIGUOUS', 'SERVICE_DEGRADED_FAIL_OPEN', 'SERVICE_UNAVAILABLE_FAIL_CLOSED', 'INTERNAL_ERROR',
  'OVERRIDE_DENY', 'OVERRIDE_ALLOW', 'POLICY_CREATED', 'POLICY_LIMIT_REACHED', 'POLICY_CREATION_THROTTLED',
  'API_KEY_SCOPE', 'TRAFFIC_ANOMALY', 'TEMPORARY_BAN', 'CREDENTIAL_STUFFING', 'ENUMERATION_SUSPECTED', 'RED_ZONE',
  'LOAD_SHED',
] as const;
export type KnownReason = (typeof KNOWN_REASONS)[number];
/** A reason code: one of KNOWN_REASONS, or a newer code this SDK does not know yet. */
export type ReasonCode = KnownReason | (string & {});

/** Where the project of every check (and of auto-created policies) comes from. */
export type ProjectRef = string | { name: string } | { id: string };

export type FailMode = 'open' | 'closed';

export interface Logger {
  warn(message: string): void;
  info?(message: string): void;
}

export interface LimitzzClientOptions {
  /** API key from Key Studio. Give it the Manage permission to create projects and policies from code. */
  apiKey: string;
  /** Default https://limitzz.duckdns.org; use your own URL for a self-hosted server. */
  baseUrl?: string;
  /** Project for checks and new policies: a name (recommended, found or created once) or { id }. */
  project?: ProjectRef;
  /** Send createIfNotExist on every check (needs a Manage key and auto-creation on for the account). */
  createIfNotExist?: boolean;
  /** Template for policies created on first use; else the account default, else the server default. */
  defaultPolicy?: PolicyTemplate;
  /** What check() answers when Limitzz cannot be reached in time (or the plan quota is used up). Default 'open'. */
  failMode?: FailMode;
  /** Timeout for check() in ms. Default 300: a slow limiter must not slow your API. */
  timeoutMs?: number;
  /** Timeout for management calls in ms. Default 5000. */
  managementTimeoutMs?: number;
  /** Outcome reports waiting to be sent; beyond this they are dropped. Default 1000. */
  feedbackQueueSize?: number;
  /** Custom fetch (tests, proxies). Default: global fetch (Node 18+). */
  fetch?: typeof fetch;
  /** Default: console.warn for problems the caller should know about once. */
  logger?: Logger;
}

export interface CheckContext {
  /** The end user's IP (not your load balancer's). */
  clientIp?: string;
  /** Your user's id; for login routes, the username being tried. */
  userId?: string;
  /** The concrete path (e.g. /orders/1003) when endpoint is a template; feeds enumeration detection. */
  path?: string;
  /** ds1.<64 hex> from @limitzz/device-signals, when your account accepts device signals. */
  deviceFingerprint?: string;
  customHeaders?: Record<string, string>;
  /** Override the client's createIfNotExist for this call. */
  createIfNotExist?: boolean;
  /** Template for this endpoint if it gets created (overrides defaultPolicy). */
  policy?: PolicyTemplate;
}

export interface Decision {
  allowed: boolean;
  /** Requests left before the caller is limited (best effort when degraded). */
  remaining: number;
  /** The caller's allowance (X-RateLimit-Limit), when known. */
  limit?: number;
  /** Seconds until the allowance refills (X-RateLimit-Reset). */
  resetSeconds?: number;
  /** On refusals: seconds to wait (Retry-After). */
  retryAfterSeconds?: number;
  decisionId?: string;
  reasons: ReasonCode[];
  policyId?: string;
  projectId?: string;
  /** The policy was created by this call (POLICY_CREATED). */
  created: boolean;
  /** The answer did not come from a normal decision: Limitzz outage, timeout, or plan quota used up (failMode applied). */
  degraded: boolean;
  /** Why the decision is degraded, when it is. */
  error?: Error;
}

/**
 * Outcome codes for feedback(). A closed list: the server rejects anything else. Authentication codes tell Limitzz
 * more than a status code (an unknown user points to a combo list, a wrong password on a real account to brute
 * force) and count as login attempts on any route.
 */
export const Outcome = {
  /** Generic success (on a login route: correct credentials). */
  SUCCESS: 'SUCCESS',
  /** Generic failure (on a login route: wrong credentials). */
  FAILURE: 'FAILURE',
  LOGIN_SUCCESS: 'LOGIN_SUCCESS',
  /** No account with that username or email. */
  LOGIN_FAILED_UNKNOWN_USER: 'LOGIN_FAILED_UNKNOWN_USER',
  /** The account exists; the password was wrong. */
  LOGIN_FAILED_BAD_PASSWORD: 'LOGIN_FAILED_BAD_PASSWORD',
  /** Your application's own lockout was triggered for the account. */
  ACCOUNT_LOCKED: 'ACCOUNT_LOCKED',
  /** A second factor (authenticator app, security key, push approval) was wrong or rejected. */
  MFA_FAILED: 'MFA_FAILED',
  /** A one-time code (SMS, email) was wrong or expired. */
  OTP_FAILED: 'OTP_FAILED',
  /** A password-reset message was sent. */
  PASSWORD_RESET_REQUESTED: 'PASSWORD_RESET_REQUESTED',
} as const;
export type FeedbackOutcome = (typeof Outcome)[keyof typeof Outcome];

export interface FeedbackReport {
  outcome?: FeedbackOutcome;
  /** The HTTP status your app answered with (404s feed enumeration detection). */
  statusCode?: number;
}
