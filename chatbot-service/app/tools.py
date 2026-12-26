"""The backend tools a chat turn may use. None of them can confirm a refund or approve a ticket."""

from typing import Any

import httpx

MAX_CALLS_PER_TURN = 3


class ToolUnavailable(Exception):
    pass


class Tools:
    """Bound to one turn. The principal is an opaque pass from the backend that names the customer."""

    def __init__(self, http: httpx.AsyncClient, service_token: str, principal: str) -> None:
        self._http = http
        self._headers = {"Authorization": f"Bearer {service_token}", "X-Principal": principal}
        self._calls = 0

    async def _call(self, name: str, body: dict[str, Any], *, read_only: bool) -> dict[str, Any]:
        self._calls += 1
        if self._calls > MAX_CALLS_PER_TURN:
            raise ToolUnavailable("turn budget spent")
        for attempt in range(2 if read_only else 1):
            try:
                response = await self._http.post(f"/internal/tools/{name}", json=body, headers=self._headers)
                if response.status_code == 200:
                    return response.json()
                if response.status_code < 500:
                    break
            except httpx.HTTPError:
                pass
        raise ToolUnavailable(name)

    async def orders(self) -> list[dict[str, Any]]:
        return (await self._call("lookup_order", {}, read_only=True))["orders"]

    async def order(self, order_ref: str) -> dict[str, Any] | None:
        found = (await self._call("lookup_order", {"orderRef": order_ref}, read_only=True))["orders"]
        return found[0] if found else None

    async def policy(self, topic: str, locale: str) -> list[dict[str, Any]]:
        return (await self._call("search_policy", {"topic": topic, "locale": locale}, read_only=True))["passages"]

    async def refunds(self, order_ref: str | None = None) -> list[dict[str, Any]]:
        body = {"orderRef": order_ref} if order_ref else {}
        return (await self._call("track_refund", body, read_only=True))["refunds"]

    async def prepare_refund(self, order_ref: str, units: list[str], reason: str, amount: str | None, locale: str) -> dict[str, Any]:
        body: dict[str, Any] = {"orderRef": order_ref, "units": units, "reason": reason, "locale": locale}
        if amount is not None:
            body["amount"] = amount
        return await self._call("prepare_refund", body, read_only=False)

    async def handoff(self, kind: str, reason: str, order_ref: str | None, locale: str) -> str:
        body = {"kind": kind, "reason": reason, "locale": locale}
        if order_ref:
            body["orderRef"] = order_ref
        return (await self._call("handoff", body, read_only=False))["caseRef"]
