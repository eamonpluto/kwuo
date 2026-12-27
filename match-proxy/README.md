# Kwuo Smart Match Proxy (Optional)

Opt-in server-side proxy for **SPEC §10.7 / Task 16**.

- Keeps any model API key **out of the APK**.
- Accepts `POST /match` with `{ "query": "...", "catalog": [{ "id": "...", "label": "..." }] }`.
- Returns **only** `{ "id": "<catalog_id>" }` or `{ "id": null }` — never invents shell commands.

## Deploy on Modal (Jev decision model)

`match-proxy/modal_app.py` calls TypeSafe AI's Jev decision model (`POST https://api.typesafe.ai/v1/systemone`, `jev-latest`) using a `choice` question over the provided catalog IDs plus `__none__`.

```bash
pip install modal
modal token set --token-id <id> --token-secret <secret>
modal secret create kwuo-jev TYPESAFE_API_KEY=<your-jev-api-key>
modal deploy match-proxy/modal_app.py
```

Health check:

```bash
curl https://<your-modal-url>/health
```

Match test:

```bash
curl -X POST https://<your-modal-url>/match \
  -H "Content-Type: application/json" \
  -d '{"query":"show disk space","catalog":[{"id":"disk_free","label":"Show free disk space"},{"id":"list_files","label":"List files"}]}'
```

## Run locally (Node fallback)

```bash
PORT=8787 node match-proxy/server.mjs
```

Health check:

```bash
curl http://127.0.0.1:8787/health
```
