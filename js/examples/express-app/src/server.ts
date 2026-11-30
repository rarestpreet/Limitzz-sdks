/**
 * Example: an Express API protected by Limitzz, with policies created from code.
 *
 *   LIMITZZ_API_KEY=<key with Manage permission> LIMITZZ_BASE_URL=http://localhost:8081 node dist/server.js
 *
 * - /orders/:id : policy created on first use (createIfNotExist) from the route template /orders/{id}
 * - /catalog    : policy declared at start-up with policies.ensure()
 * - /login      : reports login outcomes (credential-stuffing detection)
 * The k6 workload drives this app (SDK_NODE_URL) to verify the SDK end to end.
 */
import express from 'express';
import { LimitzzClient, Outcome } from '@limitzz/client';
import { limitzz } from '@limitzz/express';

const client = new LimitzzClient({
  apiKey: required('LIMITZZ_API_KEY'),
  baseUrl: process.env.LIMITZZ_BASE_URL ?? 'http://localhost:8081',
  project: process.env.LIMITZZ_PROJECT ?? 'example-express',
  createIfNotExist: true,
  defaultPolicy: {
    algorithmType: 'ANCHORED_WINDOW',
    algorithmConfig: { limit: 5, windowMs: 60_000 },
    keyStrategy: { type: 'IP' },
    failMode: 'FAIL_OPEN',
  },
  timeoutMs: 1000,
});

const app = express();
app.set('trust proxy', 'loopback'); // the k6 workload sets X-Forwarded-For to play many users
app.use(express.json());

const guard = limitzz({ client, userId: (req) => req.get('X-User-Id') ?? undefined });

app.get('/health', (_req, res) => {
  res.json({ status: 'ok' });
});

app.get('/orders/:id', guard, (req, res) => {
  const id = Number(req.params.id);
  // Odd ids "do not exist": the 404 is reported back to Limitzz automatically
  res.status(id % 2 === 1 ? 404 : 200).json({ id, limitzz: summary(req) });
});

app.get('/catalog', guard, (req, res) => {
  res.json({ items: ['a', 'b'], limitzz: summary(req) });
});

// Login gets a looser limit than the default template, so credential-stuffing detection is what stops attackers
const loginGuard = limitzz({
  client,
  userId: (req) => req.body?.username,
  policy: { algorithmType: 'ANCHORED_WINDOW', algorithmConfig: { limit: 100, windowMs: 60_000 }, keyStrategy: { type: 'IP' }, failMode: 'FAIL_OPEN' },
});

// Demo accounts; any other username is unknown
const ACCOUNTS = new Set(['alice@example.test', 'bob@example.test']);

app.post('/login', loginGuard, (req, res) => {
  const known = ACCOUNTS.has(req.body?.username);
  const ok = known && req.body?.password === 'correct-horse';
  req.limitzz?.report(ok ? Outcome.LOGIN_SUCCESS : known ? Outcome.LOGIN_FAILED_BAD_PASSWORD : Outcome.LOGIN_FAILED_UNKNOWN_USER);
  res.status(ok ? 200 : 401).json({ ok, limitzz: summary(req) });
});

function summary(req: express.Request) {
  const d = req.limitzz?.decision;
  return d && { decisionId: d.decisionId, policyId: d.policyId, projectId: d.projectId, reasons: d.reasons, created: d.created, degraded: d.degraded };
}

function required(name: string): string {
  const value = process.env[name];
  if (!value) {
    console.error(`${name} is required`);
    process.exit(1);
  }
  return value;
}

async function main() {
  // Declare a policy in code (idempotent: an existing policy is kept as it is)
  const declared = await client.policies.ensure('/catalog', {
    algorithmType: 'TOKEN_BUCKET',
    algorithmConfig: { capacity: 20, refillRate: 1, refillIntervalMs: 1000, ttlMs: 60_000 },
    keyStrategy: { type: 'IP' },
    failMode: 'FAIL_OPEN',
  });
  console.log(`catalog policy ${declared.policy.id} (${declared.created ? 'created' : 'existing'})`);

  const port = Number(process.env.PORT ?? 3100);
  const server = app.listen(port, () => console.log(`example-express listening on ${port}`));
  const stop = async () => {
    server.close();
    await client.close(); // sends queued outcome reports
    process.exit(0);
  };
  process.on('SIGTERM', stop);
  process.on('SIGINT', stop);
}

main().catch((error) => {
  console.error(error);
  process.exit(1);
});
