import http from 'node:http';

/**
 * Minimal opt-in Smart Match proxy for Kwuo (SPEC §10.7, Task 12).
 *
 * Security invariant:
 *   - Keeps API keys server-side (never shipped in the APK).
 *   - Returns ONLY a catalog action ID that exists in the provided catalog, or null.
 *   - Never invents or returns raw shell commands.
 *
 * Usage:
 *   PORT=8787 node match-proxy/server.mjs
 *
 * Optional env:
 *   MATCH_API_KEY   - reserved for upstream decision-model calls
 */
const PORT = Number(process.env.PORT || 8787);

function fallbackKeywordMatch(query, catalog) {
  const terms = String(query || '')
    .toLowerCase()
    .split(/[^a-z0-9]+/)
    .filter(Boolean);
  if (terms.length === 0) return null;

  let bestId = null;
  let bestScore = 0;

  for (const item of catalog) {
    if (!item || typeof item.id !== 'string') continue;
    const label = String(item.label || '').toLowerCase();
    const id = item.id.toLowerCase();
    let score = 0;
    for (const term of terms) {
      if (id === term) score += 3;
      if (label.includes(term)) score += 2;
    }
    if (score > bestScore) {
      bestScore = score;
      bestId = item.id;
    }
  }
  return bestScore > 0 ? bestId : null;
}

const server = http.createServer((req, res) => {
  if (req.method === 'GET' && req.url === '/health') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true }));
    return;
  }

  if (req.method !== 'POST' || req.url !== '/match') {
    res.writeHead(404, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ error: 'Not found' }));
    return;
  }

  let body = '';
  req.on('data', (chunk) => {
    body += chunk;
    if (body.length > 64 * 1024) {
      req.destroy();
    }
  });

  req.on('end', () => {
    try {
      const payload = JSON.parse(body || '{}');
      const query = String(payload.query || '').trim();
      const catalog = Array.isArray(payload.catalog) ? payload.catalog : [];
      const allowedIds = new Set(catalog.map((c) => c?.id).filter((id) => typeof id === 'string'));

      const matched = fallbackKeywordMatch(query, catalog);
      const id = matched && allowedIds.has(matched) ? matched : null;

      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ id }));
    } catch {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ error: 'Invalid JSON' }));
    }
  });
});

server.listen(PORT, '127.0.0.1', () => {
  console.log(`kwuo match-proxy listening on http://127.0.0.1:${PORT}`);
});
