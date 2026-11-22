# Shared SDK inputs

* `openapi.yaml`: copy of the Limitzz server's `docs/openapi.yaml` (generated from the running server and checked
  in its CI). Refresh it with `scripts/sync-openapi.sh <path-to-server-checkout>`; the JS types and Java models are
  checked against it.
* `fixtures/`: server responses (JSON) that every SDK must parse the same way: decisions, errors, reason codes.
