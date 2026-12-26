import { type FormEvent, useState } from "react";
import { ApiError, staffApi as api } from "../api";
import { useStepUp } from "./StaffApp";
import { type Control, problemText, words } from "./staff";
import { useLoad } from "./useLoad";

export function Operations() {
  const stepUp = useStepUp();
  const { data, error, setData } = useLoad<Control>("/api/staff/control", 5000);
  const [problem, setProblem] = useState("");

  async function act(action: () => Promise<Control>) {
    setProblem("");
    try {
      setData(await action());
    } catch (e) {
      if (!(e instanceof ApiError && e.code === "CANCELLED")) setProblem(problemText(e));
    }
  }

  if (!data) return <p className={error ? "problem" : "page-note"}>{error || "Loading…"}</p>;
  return (
    <>
      <h1>Operations</h1>
      <section className={`switch ${data.paymentsEnabled ? "" : "switch-off"}`}>
        <h2>{data.paymentsEnabled ? "Refunds are being sent" : "Refunds are stopped"}</h2>
        <p>
          {data.paymentsEnabled
            ? "Stopping blocks new refunds and new sends at once. Refunds already sent are still followed up."
            : data.resumeRequestedBy
              ? `${words(data.resumeRequestedBy)} asked to resume. A different person has to confirm.`
              : "Order status and existing requests still work. Two people are needed to resume."}
        </p>
        {data.paymentsEnabled ? (
          <button className="danger" onClick={() => act(() => api.post("/api/staff/control/stop"))}>
            Stop refunds
          </button>
        ) : (
          <button className="primary" onClick={() => act(() => stepUp(() => api.post<Control>("/api/staff/control/resume")))}>
            {data.resumeRequestedBy ? "Confirm resume" : "Ask to resume"}
          </button>
        )}
        {problem && (
          <p className="problem" role="alert">
            {problem}
          </p>
        )}
      </section>
      <dl className="facts">
        <div>
          <dt>Waiting to be sent</dt>
          <dd>{data.waitingToSend}</dd>
        </div>
        <div>
          <dt>Outcome not known yet</dt>
          <dd>{data.unresolved}</dd>
        </div>
        <div>
          <dt>Oldest unknown outcome</dt>
          <dd>{data.unresolved ? `${Math.ceil(data.oldestUnresolvedSeconds / 60)} min` : "None"}</dd>
        </div>
        <div>
          <dt>Tickets short of a reviewer</dt>
          <dd>{data.unassignedTickets}</dd>
        </div>
      </dl>
      <DemoFeed />
    </>
  );
}

const EVENTS: [string, string][] = [
  ["UNIT_RECEIVED", "Warehouse received the item"],
  ["UNIT_DAMAGE_CONFIRMED", "Inspection confirmed damage"],
  ["SHIPPED", "Order shipped"],
  ["DELIVERED", "Order delivered"],
  ["DISPUTE_OPENED", "Bank opened a dispute"],
  ["DISPUTE_CLOSED", "Bank closed the dispute"],
];

/** Plays the warehouse, carrier and bank. The endpoint exists only when the backend runs in demo mode. */
function DemoFeed() {
  const [result, setResult] = useState("");
  async function send(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const kind = String(form.get("kind"));
    try {
      const reply = await api.post<{ result: string }>("/api/staff/demo/commerce-event", {
        orderId: String(form.get("orderId")).trim(),
        kind,
        ...(kind.startsWith("UNIT_") ? { unit: String(form.get("unit")) } : {}),
      });
      setResult(reply.result === "APPLIED" ? "Event applied." : `Not applied: ${words(reply.result).toLowerCase()}.`);
    } catch (e) {
      setResult(e instanceof ApiError && e.code === "NOT_FOUND" ? "This works only in demo mode." : problemText(e));
    }
  }
  return (
    <section>
      <h2>Demo events</h2>
      <p className="lead">Stand in for the warehouse, carrier or bank to see how an open request reacts.</p>
      <form className="inline-form" onSubmit={send}>
        <label>
          Order
          <input name="orderId" placeholder="SN-10491" pattern="SN-[0-9]{5}" required />
        </label>
        <label>
          What happened
          <select name="kind">
            {EVENTS.map(([id, name]) => (
              <option key={id} value={id}>
                {name}
              </option>
            ))}
          </select>
        </label>
        <label>
          Item
          <select name="unit">
            <option>item-1</option>
            <option>item-2</option>
            <option>item-3</option>
          </select>
        </label>
        <button>Send event</button>
        <span role="status">{result}</span>
      </form>
    </section>
  );
}
