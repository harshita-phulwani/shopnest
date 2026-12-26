# Design

## The path of a refund

1. **Chat.** The browser sends a turn to the backend. The backend attaches a signed pass that names the customer
   and expires after 60 seconds, and forwards the turn to the chatbot service.
2. **Intent.** The chatbot screens the text, masks contact details and asks the model for a label. Plain code then
   decides what to ask next. It never guesses an order, an item or a reason.
3. **Quote.** The backend checks eligibility and stores an exact offer for ten minutes. The chatbot learns only its reference.
4. **Consent.** The browser fetches the refund slip straight from the backend, with a one-time code. Pressing the button
   spends that code. Writing "yes" in the chat does nothing.
5. **Admission.** In one transaction the backend locks the customer and order, checks everything again, reserves the money
   and records either a send instruction or an approval ticket.
6. **Dispatch.** The worker locks and checks again, commits `SENDING`, and only then calls the provider, once.
7. **Settlement.** A matching final answer turns the reserved money into refunded money, or frees it.

## Refund states

```mermaid
stateDiagram-v2
    [*] --> AWAIT_REVIEW: above a limit, or risk
    [*] --> READY: within limits
    AWAIT_REVIEW --> READY: approved
    AWAIT_REVIEW --> CANCELLED: rejected, expired, withdrawn, disputed
    READY --> SENDING: worker claims it
    READY --> CANCELLED: policy or order changed
    SENDING --> SUCCESS
    SENDING --> PENDING_PROVIDER
    SENDING --> UNKNOWN: no clear answer
    SENDING --> FAILED_FINAL
    UNKNOWN --> PENDING_PROVIDER
    UNKNOWN --> SUCCESS: proved by the provider
    UNKNOWN --> FAILED_FINAL: proved by the provider
    PENDING_PROVIDER --> SUCCESS
    PENDING_PROVIDER --> FAILED_FINAL
```

A database trigger rejects every other transition. Nothing leaves `UNKNOWN` because time passed.

## Who holds what

| Process | Sees customer text | Database | Can authorise | Can send money |
| --- | --- | --- | --- | --- |
| Chatbot | Yes | No | No | No |
| Backend, `api` | Passes it on, does not store it | Restricted role | Yes, with the customer's one-time code | No |
| Backend, `worker` | No | Restricted role | No | Yes, only what was authorised |
| Provider webhook | No | Through `api` | No | No |

## Where each rule is enforced

| Rule | Place |
| --- | --- |
| ₹5,000 per request, ₹10,000 in any rolling 24 hours | `Routing`, `auto_exposure()` in SQL, under the customer lock |
| Never refund more than was paid | `CHECK` constraints on `capture` and `order_unit` |
| One active claim per order, one success per claim | Partial unique indexes |
| The same key never creates two refunds | Unique `(customer_id, idempotency_key)` and a payload digest |
| Customers see only their own orders | Every query matches owner and id together, and missing and foreign orders look the same |
| Notes never reach a prompt, screen or log | Column privilege withheld from the application role |
| Audit log cannot be changed | Privilege withheld, plus a trigger that also stops the schema owner's `UPDATE` and `DELETE` |
| Limits are configuration | Signed policy release, with a hard ceiling in `application.yml` |
| "Issued" needs proof | Only the `SUCCESS` state maps to it, in Java, Python and React |

Everyone takes locks in the same order: control row, customer, order, payment, items, claim, refund, ticket.

## Choices that differ from a common approach

- **PostgreSQL rather than a document store.** The daily cap spans orders, so it needs a lock and a sum in one transaction.
- **A plain controller rather than an agent framework.** The model has no tools, so there is no loop to orchestrate.
- **An outbox table rather than a queue.** The decision and the instruction to send commit together.
- **No automatic resend.** Customers sometimes wait longer. The alternative risks paying twice.
