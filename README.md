# Limitzz SDKs

Official client libraries for the Limitzz API. This folder lives inside the Limitzz server checkout for
convenience but is ignored by its Git repository, so it can be its own repository (`git init` here).

| Folder | Packages | Status |
| :--- | :--- | :--- |
| [js/](js/) | `@limitzz/client` (Node.js 18+, TypeScript), `@limitzz/express`, `@limitzz/device-signals` (browser) | 0.1.0, not published |
| [java/](java/) | `limitzz-client` (Java 21), `limitzz-spring-boot-starter` | 0.1.0, not published |
| [shared/](shared/) | `openapi.yaml` (copy of the server spec), used to generate / check the models | |

Package names, the Maven group ID (`dev.limitzz`) and the licence are provisional until publishing (roadmap R1).

## What an SDK does

1. **Decisions**: `check(endpoint, context)` calls `POST /v1/check`. Use the route template as endpoint
   (`/orders/{id}`), never the raw path.
2. **Policies from code** (key with the *Manage* permission):
   * `project: 'checkout-service'` finds or creates the project once at start-up (`PUT /projects/by-name/{name}`);
   * `createIfNotExist: true` creates a missing policy on its first check, from your template (or the account
     default); the account must switch "Create missing policies from checks" on in Policy Studio;
   * `policies.ensure(endpoint, template)` declares a policy at start-up; an existing policy is never changed.
3. **Outcome reports**: `feedback(decisionId, { outcome, statusCode })`, fire and forget through a bounded queue,
   feeding credential-stuffing and enumeration detection. The Express and Spring integrations send status codes
   automatically and let login handlers record SUCCESS / FAILURE.

## Contract every SDK follows

* `/v1/check` is never retried automatically (a retry would count twice). Default timeout 300 ms.
* `check()` never throws for availability problems (timeout, outage, plan quota used up): it answers from the fail
  mode (`open` by default) and marks the decision `degraded`. It throws typed errors for configuration problems
  that a retry would not fix: invalid key, missing Manage permission, unknown policy, invalid template, caps.
* Every decision exposes `decisionId`, `reasons` (unknown codes passed through), `policyId`, `projectId`, `created`.
* Management calls that are safe to repeat (GET, PUT, PATCH, `projects.ensure`) are retried on network errors,
  429 and 503, honouring `Retry-After`; creates are not.
* A template that differs from an existing policy is reported once as a warning (`X-Limitzz-Policy-Template: ignored`).

## Keeping the models in sync

```bash
scripts/sync-openapi.sh ..        # copy ../docs/openapi.yaml and regenerate js/packages/client/src/generated
```

## Verification

The server repository's k6 workload drives both example apps end to end (`k6/sdk-examples.sh` in the server
checkout): policy creation from the route template on first use, limits and 429 with `Retry-After`, declared
policies, and login outcome reports ending in `CREDENTIAL_STUFFING`.
