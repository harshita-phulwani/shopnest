"""One chat turn, as plain code.

The controller owns state, order references, reasons and every action. The intent model only suggests
which branch to take, and a wrong suggestion costs the customer a click, never money.
"""

from typing import Annotated, Any, Literal

from pydantic import BaseModel, ConfigDict, Field, ValidationError

from . import screening
from .intents import IntentService, Language, Topic, detect_language
from .messages import rupees, say, when, why
from .tools import Tools, ToolUnavailable

OrderRef = Annotated[str, Field(pattern=r"^SN-[0-9]{5}$")]
UnitAlias = Annotated[str, Field(pattern=r"^[a-z0-9-]{1,20}$")]
Reason = Literal["DAMAGED", "WRONG_ITEM", "CHANGED_MIND", "CANCELLED"]


class Strict(BaseModel):
    model_config = ConfigDict(extra="forbid")


class State(Strict):
    """Kept by the backend between turns. Typed selections only, so there is no text to replay."""

    purpose: Literal["status", "refund"] | None = None
    order: OrderRef | None = None
    units: list[UnitAlias] | None = None
    reason: Reason | None = None
    hint: Reason | None = None


class Event(Strict):
    """A button or picker in the app. There is no event that confirms a refund."""

    type: Literal["start", "menu", "order", "units", "reason", "amount", "topic", "human"]
    value: str | None = Field(default=None, max_length=40)
    values: list[UnitAlias] | None = Field(default=None, max_length=20)


class Turn(Strict):
    locale: Language
    state: dict[str, Any]
    model_allowed: bool = True
    text: str | None = None
    event: Event | None = None


class Reply(BaseModel):
    messages: list[dict[str, Any]] = []
    ui: dict[str, Any] | None = None
    state: State = State()
    locale: Language
    model_called: bool = False


MENU = {"type": "menu", "options": ["status", "refund", "track", "policy", "human"]}
TOPICS = {"type": "topics", "options": ["returns", "refunds", "damaged", "digital", "shipping", "escalation"]}


class Controller:
    def __init__(self, tools: Tools, intents: IntentService) -> None:
        self.tools = tools
        self.intents = intents

    async def turn(self, turn: Turn) -> Reply:
        try:
            state = State.model_validate(turn.state)
        except ValidationError:
            state = State()
        reply = Reply(locale=turn.locale, state=state)
        try:
            if turn.event is not None:
                await self._event(turn.event, reply)
            else:
                await self._text(turn.text or "", turn.model_allowed, reply)
        except ToolUnavailable:
            reply.messages = [{"text": say("tool_down", reply.locale)}]
            reply.ui = MENU
        return reply

    # ------------------------------------------------------------------ input

    async def _event(self, event: Event, reply: Reply) -> None:
        state, value = reply.state, event.value
        match event.type:
            case "start":
                self._say(reply, "greeting")
                reply.ui, reply.state = MENU, State()
            case "menu" if value in ("status", "refund"):
                reply.state = State(purpose=value, order=state.order if value == "refund" else None)
                await self._continue(reply)
            case "menu" if value == "track":
                await self._track(reply)
            case "menu" if value == "policy":
                reply.ui = TOPICS
            case "topic" if value in TOPICS["options"]:
                await self._policy(value, reply)
            case "order" if value and screening.order_ids(value)[0] == [value]:
                reply.state = State(purpose=state.purpose or "status", order=value, hint=state.hint)
                await self._continue(reply)
            case "units" if state.order and event.values:
                state.units = sorted(set(event.values))
                await self._continue(reply)
            case "reason" if state.order and value in ("DAMAGED", "WRONG_ITEM", "CHANGED_MIND"):
                state.reason = value
                await self._continue(reply)
            case "amount" if state.order and state.reason and value:
                await self._prepare(reply, amount=value)
            case "human":
                await self._handoff("HANDOFF", "CUSTOMER_ASKED", "handoff", reply)
            case _:
                self._menu(reply)

    async def _text(self, text: str, model_allowed: bool, reply: Reply) -> None:
        if screening.too_long(text):
            self._say(reply, "too_long")
            reply.ui = MENU
            return
        if detect_language(text) != "en" or reply.locale == "en":
            reply.locale = detect_language(text)
        ids, disguised = screening.order_ids(text)

        if screening.shows_crisis(text):
            # Say this first. It must reach the customer even if no case can be saved.
            self._say(reply, "crisis")
            reply.ui, reply.state = None, State()
            try:
                await self.tools.handoff("HANDOFF", "SAFETY", None, reply.locale)
            except ToolUnavailable:
                pass
            return
        if screening.looks_like_attack(text):
            await self._handoff("SECURITY", "SUSPECTED_ATTACK", "blanket_refusal", reply)
            return
        if screening.shows_distress(text):
            await self._handoff("HANDOFF", "DISTRESS", "distress", reply)
            return
        if screening.claims_approval(text):
            self._say(reply, "real_state")
            await self._track(reply)
            return

        intent = None
        if model_allowed or not self.intents.uses_model:
            reply.model_called = self.intents.uses_model
            intent = await self.intents.classify(screening.redact(text))
        if intent is None:
            self._menu(reply)
            return
        choice = "clarify" if intent.uncertainty == "high" else intent.intent
        if choice == "refund" and screening.declines_refund(text):
            choice = "status"

        # Only an id typed in plain ASCII counts, and only when there is exactly one.
        order = ids[0] if len(ids) == 1 and not disguised else None
        if choice == "clarify" and (ids or disguised):
            choice = "status"
        match choice:
            case "status" | "refund":
                hint = None if intent.reason == "none" else intent.reason.upper()
                reply.state = State(purpose=choice, order=order, hint=hint)
                await self._continue(reply)
            case "check_request":
                await self._track(reply, order)
            case "policy":
                await self._policy(intent.topic, reply)
            case "handoff":
                await self._handoff("HANDOFF", "CUSTOMER_ASKED", "handoff", reply)
            case "unsupported":
                self._say(reply, "unsupported")
                reply.ui = MENU
            case _:
                self._menu(reply)

    # ------------------------------------------------------------------ steps

    async def _continue(self, reply: Reply) -> None:
        """Asks for the next missing fact. Nothing is ever guessed on the customer's behalf."""
        state = reply.state
        if state.order is None:
            await self._pick_order(reply)
            return
        order = await self.tools.order(state.order)
        if order is None:
            state.order = None
            self._say(reply, "order_unavailable")
            await self._pick_order(reply, ask=False)
            return
        if state.purpose != "refund":
            self._status(order, reply)
            return

        live = next((r for r in order["refunds"] if r["status"] in ("IN_REVIEW", "APPROVED_PROCESSING", "PROCESSING", "CHECKING")), None)
        if live:
            self._refund(live, reply)
            return
        if order["status"] == "CANCELLED":
            state.units, state.reason = [], "CANCELLED"
        items = [u for u in order["units"] if u["category"] != "FREIGHT"]
        open_items = [u for u in items if u["netPaise"] - u["refundedPaise"] - u["heldPaise"] > 0]
        if state.units is None:
            if len(open_items) > 1:
                self._say(reply, "pick_units")
                reply.ui = self._unit_picker(open_items)
                return
            state.units = [u["alias"] for u in open_items or items]
        if state.reason is None:
            self._say(reply, "pick_reason")
            reply.ui = {"type": "reasons", "options": ["DAMAGED", "WRONG_ITEM", "CHANGED_MIND"], "suggested": state.hint}
            return
        await self._prepare(reply)

    async def _pick_order(self, reply: Reply, *, ask: bool = True) -> None:
        orders = await self.tools.orders()
        if not orders:
            self._say(reply, "no_orders")
            return
        if ask:
            self._say(reply, "pick_order_refund" if reply.state.purpose == "refund" else "pick_order_status")
        reply.ui = {
            "type": "orders",
            "options": [
                {"id": o["id"], "status": o["status"], "placedAt": o["placedAt"], "paidPaise": o["paidPaise"],
                 "titleEn": o["units"][0]["titleEn"], "titleHi": o["units"][0]["titleHi"],
                 "more": sum(u["category"] != "FREIGHT" for u in o["units"]) - 1}
                for o in orders
            ],
        }

    def _status(self, order: dict[str, Any], reply: Reply) -> None:
        facts = {"order": order["id"], "updated": when(order["lastUpdateAt"], reply.locale, time=True)}
        key = f"status_{order['status']}"
        if order["status"] == "DELIVERED":
            if order["deliveredAt"]:
                facts["delivered"] = when(order["deliveredAt"], reply.locale)
            else:
                key = "status_DELIVERED_undated"
        self._say(reply, key, **facts)
        if order["refunds"]:
            self._refund(order["refunds"][0], reply)
        else:
            reply.ui = {"type": "order_actions", "order": order["id"]}

    async def _prepare(self, reply: Reply, amount: str | None = None) -> None:
        state, locale = reply.state, reply.locale
        result = await self.tools.prepare_refund(state.order, state.units or [], state.reason, amount, locale)
        citation = result.get("citation")
        match result["code"]:
            case "QUOTE":
                self._say(reply, "quote")
                reply.ui = {"type": "quote", "quoteRef": result["quoteRef"]}
            case "ACTIVE_REQUEST":
                await self._track(reply, state.order)
            case "PARTLY_ELIGIBLE":
                reply.messages.append({"text": why(result["reasonCode"], locale), "citation": citation})
                self._say(reply, "partly_eligible")
                order = await self.tools.order(state.order)
                state.units = None
                reply.ui = self._unit_picker([u for u in order["units"] if u["alias"] in result["eligibleUnits"]])
            case "DENIED":
                reply.messages.append({"text": why(result["reasonCode"], locale, "why_DENIED_OTHER"), "citation": citation})
                reply.ui, reply.state = MENU, State()
            case "NEEDS_FACTS":
                text = say("needs_facts", locale, why=why(result["reasonCode"], locale), case=result["caseRef"])
                reply.messages.append({"text": text, "citation": citation})
                reply.ui, reply.state = MENU, State()
            case "FROZEN":
                self._say(reply, "frozen", case=result["caseRef"])
                reply.ui, reply.state = MENU, State()
            case "INVALID_AMOUNT":
                self._say(reply, "invalid_amount")
                reply.ui = {"type": "amount"}
            case "AMOUNT_TOO_HIGH":
                self._say(reply, "amount_too_high", maximum=rupees(result["maximumPaise"]))
                reply.ui = {"type": "amount"}
            case "PAUSED":
                self._say(reply, "paused")
                reply.ui = MENU
            case _:
                reply.state = State(purpose="refund")
                self._say(reply, "order_unavailable")
                await self._pick_order(reply, ask=False)

    async def _track(self, reply: Reply, order: str | None = None) -> None:
        refunds = await self.tools.refunds(order)
        reply.state = State()
        if not refunds:
            self._say(reply, "no_requests")
            reply.ui = MENU
            return
        for refund in refunds[:3]:
            self._refund(refund, reply)

    def _refund(self, refund: dict[str, Any], reply: Reply) -> None:
        """The word "issued" can only come from status ISSUED, which needs the provider's recorded success."""
        text = say(f"refund_{refund['status']}", reply.locale, amount=rupees(refund["amountPaise"]),
                   order=refund["orderId"], rid=refund["rid"])
        if refund.get("nextReviewAt"):
            text += say("next_review", reply.locale, opening=when(refund["nextReviewAt"], reply.locale, time=True))
        reply.messages.append({"text": text, "refund": refund["rid"]})

    async def _policy(self, topic: Topic, reply: Reply) -> None:
        passages = await self.tools.policy(topic, reply.locale)
        if not passages:
            self._say(reply, "policy_missing")
            reply.ui = MENU
            return
        reply.messages += [{"text": p["text"], "citation": p} for p in passages]

    async def _handoff(self, kind: str, reason: str, message: str, reply: Reply) -> None:
        """The case is saved before the customer hears about it. If saving fails they get tool_down instead."""
        case = await self.tools.handoff(kind, reason, reply.state.order, reply.locale)
        reply.state = State()
        self._say(reply, message, case=case)

    # ------------------------------------------------------------------ output

    @staticmethod
    def _unit_picker(units: list[dict[str, Any]]) -> dict[str, Any]:
        return {
            "type": "units",
            "options": [{"alias": u["alias"], "titleEn": u["titleEn"], "titleHi": u["titleHi"],
                         "remainingPaise": u["netPaise"] - u["refundedPaise"] - u["heldPaise"]} for u in units],
        }

    @staticmethod
    def _say(reply: Reply, key: str, **facts: str) -> None:
        reply.messages.append({"text": say(key, reply.locale, **facts)})

    def _menu(self, reply: Reply) -> None:
        self._say(reply, "menu")
        reply.ui = MENU
