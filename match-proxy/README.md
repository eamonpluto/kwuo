# Kwuo Smart Match Proxy (Optional)

Opt-in server-side proxy for **SPEC §10.7 / Task 12**.

- Keeps any model API key **out of the APK**.
- Accepts `POST /match` with `{ "query": "...", "catalog": [{ "id": "...", "label": "..." }] }`.
- Returns **only** `{ "id": "<catalog_id>" }` or `{ "id": null }` — never invents shell commands.

## Run locally

```bash
PORT=8787 node match-proxy/server.mjs
```

Health check:

```bash
curl http://127.0.0.1:8787/health
```
