"""A stand-in for the third-party payment gateway, for local development only.

It keeps its own books, honours idempotency keys and can misbehave on request:

  success       refund completes, reply arrives
  lost_reply    refund completes, but the caller waits until it times out
  never_arrived nothing happens and the caller times out
  pending       refund completes about 10 seconds later, announced by webhook
  fail          refund is finally declined
"""

import asyncio
import hashlib
import hmac
import json
import os
import secrets
from typing import Annotated, Literal

import httpx
from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel, ConfigDict, Field

SEND_KEY = os.environ["GATEWAY_SEND_KEY"]
READ_KEY = os.environ["GATEWAY_READ_KEY"]
WEBHOOK_SECRET = os.environ["GATEWAY_WEBHOOK_SECRET"]
WEBHOOK_URL = os.environ.get("WEBHOOK_URL", "http://localhost:8080/api/webhooks/gateway")

Mode = Literal["success", "lost_reply", "never_arrived", "pending", "fail"]
app = FastAPI(title="Gateway simulator")
refunds: dict[str, dict] = {}  # by merchant reference
keys: dict[str, str] = {}  # idempotency key to merchant reference
background: set[asyncio.Task] = set()
mode: Mode = "success"


class Refund(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    merchant_ref: str
    payment_id: str
    amount_paise: int = Field(gt=0)
    currency: Literal["INR"]


def require(authorization: str, key: str) -> None:
    if not hmac.compare_digest(authorization.encode(), f"Bearer {key}".encode()):
        raise HTTPException(401)


async def announce(record: dict) -> None:
    raw = json.dumps({"event_id": f"evt_{secrets.token_hex(8)}", **record}).encode()
    signature = hmac.new(WEBHOOK_SECRET.encode(), raw, hashlib.sha256).hexdigest()
    headers = {"X-Gateway-Signature": signature, "Content-Type": "application/json"}
    async with httpx.AsyncClient(timeout=5) as http:
        for delay in (0, 2, 5, 15):
            await asyncio.sleep(delay)
            try:
                if (await http.post(WEBHOOK_URL, content=raw, headers=headers)).status_code == 200:
                    return
            except httpx.HTTPError:
                continue


async def finish_later(record: dict) -> None:
    await asyncio.sleep(10)
    record["status"] = "processed"
    await announce(record)


def start(work) -> None:
    task = asyncio.create_task(work)
    background.add(task)
    task.add_done_callback(background.discard)


@app.post("/v1/refunds")
async def create(
    body: Refund,
    authorization: Annotated[str, Header()] = "",
    idempotency_key: Annotated[str, Header()] = "",
) -> dict:
    require(authorization, SEND_KEY)
    if not idempotency_key:
        raise HTTPException(400, "Idempotency-Key is required")
    if idempotency_key in keys:
        record = refunds[keys[idempotency_key]]
        if any(record[k] != v for k, v in body.model_dump().items()):
            raise HTTPException(409, "Key was used for a different refund")
        return record
    if mode == "never_arrived":
        await asyncio.sleep(8)
        raise HTTPException(504)
    status = {"pending": "pending", "fail": "failed"}.get(mode, "processed")
    record = {**body.model_dump(), "refund_id": f"rfnd_{secrets.token_hex(7)}", "status": status}
    refunds[body.merchant_ref] = record
    keys[idempotency_key] = body.merchant_ref
    if mode == "pending":
        start(finish_later(record))
    if mode == "lost_reply":
        await asyncio.sleep(8)
    return record


@app.get("/v1/refunds/{merchant_ref}")
def read(merchant_ref: str, authorization: Annotated[str, Header()] = "") -> dict:
    require(authorization, READ_KEY)
    if merchant_ref not in refunds:
        raise HTTPException(404)
    return refunds[merchant_ref]


@app.get("/simulator")
def books() -> dict:
    return {"mode": mode, "refunds": list(refunds.values())}


@app.post("/simulator/mode/{new_mode}")
def set_mode(new_mode: Mode) -> dict:
    global mode
    mode = new_mode
    return {"mode": mode}
