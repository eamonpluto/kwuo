"""
Kwuo Smart Match proxy deployed on Modal, backed by TypeSafe AI's Jev decision model.

Security invariants:
  - Keeps TYPESAFE_API_KEY server-side in a Modal Secret (never shipped in the APK).
  - Returns ONLY {"id": "<catalog_id>"} where <catalog_id> is in the provided catalog,
    or {"id": null} when no option matches with sufficient confidence.
  - Never invents or returns raw shell commands.

Deploy:
  modal secret create kwuo-jev TYPESAFE_API_KEY=<your-key>
  modal deploy match-proxy/modal_app.py
"""

import os
from typing import Any

import modal

app = modal.App("kwuo-smart-match")

image = modal.Image.debian_slim(python_version="3.12").pip_install(
    "fastapi[standard]>=0.115.0",
    "httpx>=0.27.0",
)

JEV_API_URL = os.environ.get("TYPESAFE_API_URL", "https://api.typesafe.ai/v1/systemone")
JEV_MODEL = os.environ.get("JEV_MODEL", "jev-latest")
MIN_CONFIDENCE = float(os.environ.get("MIN_CONFIDENCE", "0.35"))
NONE_OPTION = "__none__"


def fallback_keyword_match(query: str, catalog: list[dict[str, Any]]) -> str | None:
    import re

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
)
@modal.asgi_app()
def web():
    import httpx
    from fastapi import FastAPI, HTTPException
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
        return {"ok": True, "jev_configured": has_key, "model": JEV_MODEL}

    @api.post("/match", response_model=MatchResponse)
    async def match(req: MatchRequest):
        query = req.query.strip()
        if not query or not req.catalog:
            return MatchResponse(id=None, source="empty", confidence=None)

        allowed_ids = {item.id for item in req.catalog if item.id}
        if not allowed_ids:
            return MatchResponse(id=None, source="empty", confidence=None)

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
