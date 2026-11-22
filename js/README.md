# Limitzz for JavaScript / TypeScript

pnpm workspace:

| Package | What |
| :--- | :--- |
| [`@limitzz/client`](packages/client) | Framework-free client on native `fetch` (Node 18+): decisions, outcome reports, projects and policies |
| [`@limitzz/express`](packages/express) | Express middleware: checks each route by its template, answers 429, reports status codes |
| [`@limitzz/device-signals`](packages/device-signals) | Browser collector for the consent-based device summary |
| [`examples/express-app`](examples/express-app) | Example API used by the k6 end-to-end checks |

```bash
pnpm install
pnpm -r run build
LIMITZZ_API_KEY=... LIMITZZ_BASE_URL=http://localhost:8081 node examples/express-app/dist/server.js
```
