# @limitzz/client

Limitzz client for Node.js 18+ (ESM and CommonJS, TypeScript types generated from the server's OpenAPI spec).

```ts
import { LimitzzClient } from '@limitzz/client';

const limitzz = new LimitzzClient({
  apiKey: process.env.LIMITZZ_API_KEY!,      // Manage permission needed for projects / policies / createIfNotExist
  project: 'checkout-service',                // found or created once
  createIfNotExist: true,                     // create a missing policy on its first check
  defaultPolicy: {
    algorithmType: 'ANCHORED_WINDOW',
    algorithmConfig: { limit: 100, windowMs: 60_000 },
    keyStrategy: { type: 'IP' },
    failMode: 'FAIL_OPEN',
  },
});

const decision = await limitzz.check('/orders/{id}', { clientIp, userId, path: '/orders/1003' });
if (!decision.allowed) {
  // 429 with Retry-After: decision.retryAfterSeconds
}
limitzz.feedback(decision.decisionId, { statusCode: 200 });   // fire and forget
```

## Options

| Option | Default | |
| :--- | :--- | :--- |
| `apiKey` | required | |
| `baseUrl` | `https://limitzz.duckdns.org` | self-hosted: your URL |
| `project` | none | `'name'`, `{ name }` or `{ id }` |
| `createIfNotExist` | `false` | needs Manage and the account switch in Policy Studio |
| `defaultPolicy` | account default, else 60/min per IP | template for created policies |
| `failMode` | `'open'` | answer when Limitzz is unreachable, slow or out of quota |
| `timeoutMs` | `300` | for `check()` |
| `managementTimeoutMs` | `5000` | projects, policies, feedback |
| `feedbackQueueSize` | `1000` | reports beyond this are dropped |

## Management (Manage permission)

```ts
const project = await limitzz.projects.ensure('checkout-service');          // idempotent
const { policy, created, templateIgnored } = await limitzz.policies.ensure('/checkout', template);
await limitzz.policies.setStatus(policy.id!, 'INACTIVE');
const page = await limitzz.policies.list({ size: 50 });
```

Deleting is not possible with an API key (use the console).

## Errors

`check()` returns a degraded decision for outages, timeouts and plan quota; it throws for configuration problems:
`AuthenticationError` (401), `ScopeError` (missing Manage), `CallerNotAllowedError`, `LimitReachedError` (project /
policy caps), `NotFoundError`, `ValidationError` (`fieldErrors`), `ThrottledError` (e.g. too many auto-created policies
per minute; `retryAfterSeconds`). Management calls also throw `ConflictError` and `NetworkError`.

Call `await limitzz.close()` on shutdown to send queued outcome reports.
