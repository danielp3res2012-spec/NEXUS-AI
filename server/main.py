import asyncio
import hmac
import os
import time
from collections import defaultdict, deque
from typing import Deque

import httpx
from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field


app = FastAPI(title="NEXUS AI Gateway", version="1.0.0")
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=False,
    allow_methods=["GET", "POST"],
    allow_headers=["Authorization", "Content-Type"],
)

_rate_lock = asyncio.Lock()
_requests: dict[str, Deque[float]] = defaultdict(deque)
RATE_LIMIT = 20
RATE_WINDOW_SECONDS = 60


class AnswerRequest(BaseModel):
    message: str = Field(min_length=1, max_length=4000)
    language: str = Field(default="es", max_length=12)


async def check_rate_limit(client_ip: str) -> None:
    now = time.monotonic()
    async with _rate_lock:
        bucket = _requests[client_ip]
        while bucket and now - bucket[0] > RATE_WINDOW_SECONDS:
            bucket.popleft()
        if len(bucket) >= RATE_LIMIT:
            raise HTTPException(status_code=429, detail="Demasiadas solicitudes. Inténtalo más tarde.")
        bucket.append(now)


@app.get("/health")
async def health():
    configured = all(os.getenv(name) for name in (
        "NEXUS_CLIENT_TOKEN", "NEXUS_PROVIDER_API_KEY", "NEXUS_MODEL"
    ))
    return {"ok": True, "provider_configured": configured}


@app.post("/v1/answer")
async def answer(payload: AnswerRequest, request: Request,
                 authorization: str | None = Header(default=None)):
    client_token = os.getenv("NEXUS_CLIENT_TOKEN", "")
    if not client_token:
        raise HTTPException(status_code=503, detail="El servidor no está configurado.")
    supplied = authorization.removeprefix("Bearer ").strip() if authorization else ""
    if not hmac.compare_digest(supplied, client_token):
        raise HTTPException(status_code=401, detail="Autorización no válida.")

    await check_rate_limit(request.client.host if request.client else "unknown")

    api_key = os.getenv("NEXUS_PROVIDER_API_KEY", "")
    model = os.getenv("NEXUS_MODEL", "")
    base_url = os.getenv("NEXUS_PROVIDER_BASE_URL", "https://api.openai.com/v1").rstrip("/")
    if not api_key or not model:
        raise HTTPException(status_code=503, detail="Falta configurar el proveedor de IA.")

    body = {
        "model": model,
        "messages": [
            {
                "role": "system",
                "content": (
                    "Eres NEXUS AI, un asistente útil, preciso y prudente. "
                    "Responde en español salvo que el usuario solicite otro idioma. "
                    "Si no sabes algo, dilo claramente y no inventes datos."
                ),
            },
            {"role": "user", "content": payload.message},
        ],
        "temperature": 0.6,
        "max_tokens": 700,
    }

    try:
        async with httpx.AsyncClient(timeout=httpx.Timeout(45.0, connect=10.0)) as client:
            response = await client.post(
                base_url + "/chat/completions",
                headers={"Authorization": f"Bearer {api_key}", "Content-Type": "application/json"},
                json=body,
            )
        response.raise_for_status()
        data = response.json()
        answer_text = data["choices"][0]["message"]["content"]
        if not isinstance(answer_text, str) or not answer_text.strip():
            raise ValueError("Respuesta vacía del proveedor")
        return {"response": answer_text.strip()[:12000]}
    except (httpx.HTTPError, KeyError, IndexError, TypeError, ValueError):
        raise HTTPException(status_code=502, detail="El proveedor de IA no respondió correctamente.")
