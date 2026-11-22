# @limitzz/express

Express middleware on `@limitzz/client`. Attach it to routes, so the policy endpoint is the route template
(`/orders/:id` becomes `/orders/{id}`), which makes `createIfNotExist` safe:

```ts
import { limitzz } from '@limitzz/express';

const guard = limitzz({
  client: { apiKey: process.env.LIMITZZ_API_KEY!, project: 'shop', createIfNotExist: true },
  userId: (req) => req.user?.id,
});

app.get('/orders/:id', guard, handler);
app.post('/login', guard, async (req, res) => {
  const ok = await verify(req.body);
  req.limitzz?.report(ok ? 'SUCCESS' : 'FAILURE');      // sent with the status code when the response ends
  res.status(ok ? 200 : 401).end();
});
```

* Blocked requests get `429` with `Retry-After`, `X-RateLimit-*` and `{ error, message, retryAfter, decisionId, reasons }`
  (or your `onBlocked`).
* Allowed requests get their status code reported to `/v1/feedback` (one report per decision), feeding enumeration
  (404s) and credential-stuffing detection.
* Mounted with `app.use` (no route yet), the raw path is used and policies are never auto-created from it.
* Client IP: `req.ip`; set Express `trust proxy` behind a load balancer. The browser device summary is read from
  `X-Device-Signals` (from `@limitzz/device-signals`) when present.
* If Limitzz is unreachable the request continues per `failMode`; configuration errors are logged once and the
  request continues.
