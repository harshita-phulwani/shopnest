"""HTTP entry point. Only the Java backend calls this service, never a browser."""

import hmac
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

import httpx
from fastapi import FastAPI, Header, HTTPException, Request

from . import config, intents
from .controller import Controller, Reply, Turn
from .tools import Tools


@asynccontextmanager
async def lifespan(app: FastAPI) -> AsyncIterator[None]:
    settings = config.load()
    app.state.settings = settings
    app.state.intents = intents.build(settings)
    async with httpx.AsyncClient(base_url=settings.backend_url, timeout=1.5) as http:
        app.state.http = http
        yield


app = FastAPI(title="ShopNest chatbot", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok"}


@app.post("/v1/turn")
async def turn(
    body: Turn,
    request: Request,
    authorization: str = Header(default=""),
    x_principal: str = Header(default=""),
) -> Reply:
    settings = request.app.state.settings
    if not hmac.compare_digest(authorization.encode(), f"Bearer {settings.service_token}".encode()) or not x_principal:
        raise HTTPException(status_code=401, detail="UNAUTHENTICATED")
    tools = Tools(request.app.state.http, settings.service_token, x_principal)
    return await Controller(tools, request.app.state.intents).turn(body)
