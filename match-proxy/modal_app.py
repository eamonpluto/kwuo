"""
Kwuo Smart Match proxy deployed on Modal, backed by TypeSafe AI's Jev decision model.

Security invariants:
  - Keeps TYPESAFE_API_KEY server-side in a Modal Secret (never shipped in the APK).
  - Returns ONLY {"id": "<catalog_id>"} where <catalog_id> is in the provided catalog,
    or {"id": null} when no option matches with sufficient confidence.
  - Never invents or returns raw shell commands.

Abuse limits (persisted across container restarts via modal.Dict):
  - Per-IP limit:        PER_IP_PER_MINUTE (default 20), PER_IP_PER_DAY (default 200)
  - Per-install limit:   PER_INSTALL_PER_MINUTE (default 20), PER_INSTALL_PER_DAY (default 150)
  - Global daily cap:    GLOBAL_DAILY_CAP (default 2000)
  - Low max containers:  MAX_CONTAINERS = 2

Deploy:
  modal secret create kwuo-jev TYPESAFE_API_KEY=<your-key>
  modal deploy match-proxy/modal_app.py
"""

import os
import re
import time
from datetime import datetime, timezone
from typing import Any

import modal

app = modal.App("kwuo-smart-match")

limits_dict = modal.Dict.from_name("kwuo-smart-match-limits", create_if_missing=True)

image = modal.Image.debian_slim(python_version="3.12").pip_install(
    "fastapi[standard]>=0.115.0",
    "httpx>=0.27.0",
)

JEV_API_URL = os.environ.get("TYPESAFE_API_URL", "https://api.typesafe.ai/v1/systemone")
JEV_MODEL = os.environ.get("JEV_MODEL", "jev-latest")
MIN_CONFIDENCE = float(os.environ.get("MIN_CONFIDENCE", "0.35"))
NONE_OPTION = "__none__"

PER_IP_PER_MINUTE = int(os.environ.get("PER_IP_PER_MINUTE", "20"))
PER_IP_PER_DAY = int(os.environ.get("PER_IP_PER_DAY", "200"))
PER_INSTALL_PER_MINUTE = int(os.environ.get("PER_INSTALL_PER_MINUTE", "20"))
PER_INSTALL_PER_DAY = int(os.environ.get("PER_INSTALL_PER_DAY", "150"))
GLOBAL_DAILY_CAP = int(os.environ.get("GLOBAL_DAILY_CAP", "2000"))

_INSTALL_ID_RE = re.compile(r"^[a-zA-Z0-9._-]{8,64}$")


def _today_key() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%d")


def _minute_key() -> str:
    return str(int(time.time() // 60))


def _incr_counter(key: str, limit: int) -> tuple[bool, int]:
    """Increment a persistent counter in modal.Dict. Returns (allowed, new_value)."""
    current = int(limits_dict.get(key, 0))
    if current >= limit:
        return False, current
    new_val = current + 1
    limits_dict[key] = new_val
    return True, new_val


def fallback_keyword_match(query: str, catalog: list[dict[str, Any]]) -> str | None:
    terms = [t for t in re.split(r"[^a-z0-9]+", (query or "").lower()) if t]
    if not terms:
        return None

    best_id: str | None = None
    best_score = 0

    for item in catalog:
        item_id = item.get("id")
        if not isinstance(item_id, str) or not item_id:
            continue
        label = str(item.get("label", "")).lower()
        id_lower = item_id.lower()
        score = 0
        for term in terms:
            if id_lower == term:
                score += 3
            if term in label:
                score += 2
        if score > best_score:
            best_score = score
            best_id = item_id

    return best_id if best_score > 0 else None


@app.function(
    image=image,
    secrets=[modal.Secret.from_name("kwuo-jev")],
    timeout=15,
    max_containers=2,
)
@modal.asgi_app()
def web():
    import httpx
    from fastapi import FastAPI, HTTPException, Request
    from pydantic import BaseModel, Field

    api = FastAPI(title="Kwuo Smart Match Proxy")

    class CatalogItem(BaseModel):
        id: str
        label: str = ""

    class MatchRequest(BaseModel):
        query: str = Field(..., max_length=500)
        catalog: list[CatalogItem] = Field(..., max_length=254)

    class MatchResponse(BaseModel):
        id: str | None
        source: str = "jev"
        confidence: float | None = None

    @api.get("/health")
    async def health():
        has_key = bool(os.environ.get("TYPESAFE_API_KEY") or os.environ.get("JEV_API_KEY"))
        day = _today_key()
        global_used = int(limits_dict.get(f"global:{day}", 0))
        return {
            "ok": True,
            "jev_configured": has_key,
            "model": JEV_MODEL,
            "limits": {
                "per_ip_per_minute": PER_IP_PER_MINUTE,
                "per_ip_per_day": PER_IP_PER_DAY,
                "per_install_per_minute": PER_INSTALL_PER_MINUTE,
                "per_install_per_day": PER_INSTALL_PER_DAY,
                "global_daily_cap": GLOBAL_DAILY_CAP,
                "global_used_today": global_used,
            },
        }

    @api.post("/match", response_model=MatchResponse)
    async def match(req: MatchRequest, request: Request):
        query = req.query.strip()
        if not query or not req.catalog:
            return MatchResponse(id=None, source="empty", confidence=None)

        allowed_ids = {item.id for item in req.catalog if item.id}
        if not allowed_ids:
            return MatchResponse(id=None, source="empty", confidence=None)

        # Abuse limits (persistent across container restarts via modal.Dict)
        day = _today_key()
        minute = _minute_key()
        forwarded = request.headers.get("x-forwarded-for", "")
        client_ip = (forwarded.split(",")[0].strip() if forwarded else "") or (
            request.client.host if request.client else "unknown"
        )
        raw_install_id = request.headers.get("x-kwuo-install-id", "").strip()
        install_id = raw_install_id if _INSTALL_ID_RE.match(raw_install_id) else None

        ok, _ = _incr_counter(f"global:{day}", GLOBAL_DAILY_CAP)
        if not ok:
            raise HTTPException(status_code=429, detail="Global daily limit reached")

        ok, _ = _incr_counter(f"ip_min:{client_ip}:{minute}", PER_IP_PER_MINUTE)
        if not ok:
            raise HTTPException(status_code=429, detail="Per-IP rate limit exceeded")

        ok, _ = _incr_counter(f"ip_day:{client_ip}:{day}", PER_IP_PER_DAY)
        if not ok:
            raise HTTPException(status_code=429, detail="Per-IP daily limit exceeded")

        if install_id:
            ok, _ = _incr_counter(f"inst_min:{install_id}:{minute}", PER_INSTALL_PER_MINUTE)
            if not ok:
                raise HTTPException(status_code=429, detail="Per-install rate limit exceeded")

            ok, _ = _incr_counter(f"inst_day:{install_id}:{day}", PER_INSTALL_PER_DAY)
            if not ok:
                raise HTTPException(status_code=429, detail="Per-install daily limit exceeded")

        api_key = os.environ.get("TYPESAFE_API_KEY") or os.environ.get("JEV_API_KEY")
        if not api_key:
            matched = fallback_keyword_match(query, [c.model_dump() for c in req.catalog])
            return MatchResponse(
                id=matched if matched in allowed_ids else None,
                source="keyword",
                confidence=None,
            )

        # Jev Choice supports up to 255 options; reserve one for NONE_OPTION.
        options: dict[str, str] = {}
        for item in req.catalog[:254]:
            if item.id:
                options[item.id] = item.label or item.id
        options[NONE_OPTION] = "None of the listed catalog actions match this request."

        payload = {
            "model": JEV_MODEL,
            "state": {"user_request": query},
            "questions": {
                "catalog_action": {
                    "type": "choice",
                    "instructions": (
                        "Pick the single catalog action that best satisfies the user's request "
                        "for an Android terminal assistant. Choose __none__ if no action fits."
                    ),
                    "criteria": options,
                }
            },
        }

        try:
            async with httpx.AsyncClient(timeout=8.0) as client:
                resp = await client.post(
                    JEV_API_URL,
                    headers={
                        "Authorization": f"Bearer {api_key}",
                        "Content-Type": "application/json",
                    },
                    json=payload,
                )
        except httpx.HTTPError as exc:
            raise HTTPException(status_code=502, detail=f"Upstream Jev request failed: {exc}")

        if resp.status_code != 200:
            raise HTTPException(
                status_code=502,
                detail=f"Upstream Jev returned HTTP {resp.status_code}",
            )

        data = resp.json()
        answer = (data.get("answers") or {}).get("catalog_action") or {}
        choice = answer.get("choice")
        confidence = answer.get("confidence")

        if (
            not isinstance(choice, str)
            or choice == NONE_OPTION
            or choice not in allowed_ids
            or (isinstance(confidence, (int, float)) and confidence < MIN_CONFIDENCE)
        ):
            return MatchResponse(id=None, source="jev", confidence=confidence)

        return MatchResponse(id=choice, source="jev", confidence=confidence)

    return api
