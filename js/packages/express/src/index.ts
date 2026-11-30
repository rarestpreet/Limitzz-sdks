import type { NextFunction, Request, RequestHandler, Response } from 'express';
import { LimitzzClient } from '@limitzz/client';
import type { CheckContext, Decision, FeedbackOutcome, LimitzzClientOptions, PolicyTemplate } from '@limitzz/client';

export interface LimitzzRequestState {
  decision: Decision;
  /**
   * Record an authentication outcome (e.g. Outcome.LOGIN_FAILED_UNKNOWN_USER); sent with the status code when the
   * response finishes.
   */
  report(outcome: FeedbackOutcome): void;
}

declare global {
  // eslint-disable-next-line @typescript-eslint/no-namespace
  namespace Express {
    interface Request {
      /** Set by the Limitzz middleware on allowed requests. */
      limitzz?: LimitzzRequestState;
    }
  }
}

export interface LimitzzMiddlewareOptions {
  /** A client, or options to create one. */
  client: LimitzzClient | LimitzzClientOptions;
  /**
   * The policy endpoint for a request. Default: the matched route template (e.g. /orders/{id}) when the middleware
   * is attached to a route, else the raw path (createIfNotExist is then not sent: raw paths would create one policy
   * per URL).
   */
  endpoint?: (req: Request) => string | undefined;
  /** Your user's id (for user-based policies and credential-stuffing detection). */
  userId?: (req: Request) => string | undefined;
  /** The end user's IP. Default: req.ip (configure Express "trust proxy" behind a load balancer). */
  clientIp?: (req: Request) => string | undefined;
  /** Skip Limitzz for some requests (health checks, static files). */
  skip?: (req: Request) => boolean;
  /** Template if this route's policy gets created on first use. */
  policy?: PolicyTemplate;
  /** Called instead of the default 429 answer. */
  onBlocked?: (req: Request, res: Response, decision: Decision) => void;
  /** Report the response status code to /v1/feedback (404s feed enumeration detection). Default true. */
  reportStatus?: boolean;
  /** Header carrying the browser's device summary from @limitzz/device-signals. Default X-Device-Signals. */
  deviceSignalsHeader?: string;
  /** Called when Limitzz answered degraded or a configuration error happened (the request continues per failMode). */
  onError?: (error: Error, req: Request) => void;
}

const DEVICE_SIGNAL = /^ds1\.[0-9a-f]{64}$/;

/**
 * Express middleware. Attach it to routes so the endpoint is the route template:
 *
 *   const guard = limitzz({ client: { apiKey, project: 'shop', createIfNotExist: true } });
 *   app.get('/orders/:id', guard, handler);          // policy endpoint: /orders/{id}
 *   app.post('/login', guard, (req, res) => { ...; req.limitzz?.report(ok ? 'SUCCESS' : 'FAILURE'); });
 */
export function limitzz(options: LimitzzMiddlewareOptions): RequestHandler {
  const client = options.client instanceof LimitzzClient ? options.client : new LimitzzClient(options.client);
  const reportStatus = options.reportStatus ?? true;
  const deviceHeader = (options.deviceSignalsHeader ?? 'X-Device-Signals').toLowerCase();

  return async function limitzzMiddleware(req: Request, res: Response, next: NextFunction) {
    if (options.skip?.(req)) return next();

    const template = routeTemplate(req);
    const endpoint = options.endpoint?.(req) ?? template ?? req.path;
    const fromTemplate = Boolean(options.endpoint) || template !== undefined;
    const device = req.get(deviceHeader);
    const context: CheckContext = {
      clientIp: options.clientIp ? options.clientIp(req) : req.ip,
      userId: options.userId?.(req),
      path: req.originalUrl.split('?')[0],
      deviceFingerprint: device && DEVICE_SIGNAL.test(device) ? device : undefined,
      policy: options.policy,
    };
    if (!fromTemplate) {
      context.createIfNotExist = false; // never create policies from raw paths
    }

    let decision: Decision;
    try {
      decision = await client.check(endpoint, context);
    } catch (error) {
      // Configuration problem (bad key, missing permission, unknown policy): keep serving, tell the operator
      options.onError?.(error as Error, req);
      if (!options.onError) client.warnOnce(`express:${(error as Error).name}`, `Limitzz: ${(error as Error).message}`);
      return next();
    }
    if (decision.degraded && decision.error) options.onError?.(decision.error, req);

    if (decision.limit !== undefined) res.setHeader('X-RateLimit-Limit', String(decision.limit));
    res.setHeader('X-RateLimit-Remaining', String(Math.max(0, decision.remaining)));
    if (decision.resetSeconds !== undefined) res.setHeader('X-RateLimit-Reset', String(decision.resetSeconds));

    if (!decision.allowed) {
      if (decision.retryAfterSeconds !== undefined) res.setHeader('Retry-After', String(decision.retryAfterSeconds));
      if (options.onBlocked) return options.onBlocked(req, res, decision);
      return res.status(429).json({
        error: 'Too Many Requests',
        message: 'Rate limit exceeded. Retry later.',
        retryAfter: decision.retryAfterSeconds,
        decisionId: decision.decisionId,
        reasons: decision.reasons,
      });
    }

    // One report per decision, sent when the response is done: the outcome (if the handler gave one) and the status
    let outcome: FeedbackOutcome | undefined;
    req.limitzz = { decision, report: (o: FeedbackOutcome) => { outcome = o; } };
    if (decision.decisionId && !decision.degraded) {
      res.on('finish', () => {
        if (outcome || reportStatus) {
          client.feedback(decision.decisionId, { outcome, statusCode: reportStatus ? res.statusCode : undefined });
        }
      });
    }
    return next();
  };
}

/** /orders/:id mounted under /api -> /api/orders/{id}; undefined outside a route (app.use). */
function routeTemplate(req: Request): string | undefined {
  const routePath = (req.route as { path?: unknown } | undefined)?.path;
  if (typeof routePath !== 'string') return undefined;
  const full = `${req.baseUrl ?? ''}${routePath}`;
  return full.replace(/:([A-Za-z0-9_]+)\??/g, '{$1}') || '/';
}

export { LimitzzClient, Outcome } from '@limitzz/client';
export type { Decision, FeedbackOutcome, LimitzzClientOptions, PolicyTemplate } from '@limitzz/client';
