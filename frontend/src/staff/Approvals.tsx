import { useState } from "react";
import { ApiError, staffApi as api } from "../api";
import { dayTime, rupees } from "../format";
import { useStepUp } from "./StaffApp";
import { problemText, type Ticket, words } from "./staff";
import { useLoad } from "./useLoad";

const APPROVE = ["EVIDENCE_VERIFIED", "WITHIN_POLICY"];
const REJECT = ["EVIDENCE_INSUFFICIENT", "OUTSIDE_POLICY", "SUSPECTED_ABUSE"];
const RESULT: Record<string, string> = {
  APPROVED: "Approved. The refund is on its way to the payment worker.",
  PART_VOTED: "Your approval is recorded. One more person has to approve.",
  REJECTED: "Rejected. The customer's request is closed.",
  INVALIDATED: "The order or policy changed since this was requested, so the ticket was closed without a refund.",
};

export function Approvals() {
  const { data, error, reload } = useLoad<Ticket[]>("/api/staff/tickets");
  const [note, setNote] = useState("");
  return (
    <>
      <h1>Approvals</h1>
      <p className="lead">Tickets are assigned to you at random. Approving can lift a limit, but never a policy rule.</p>
      {note && (
        <p className="notice" role="status">
          {note}
        </p>
      )}
      {error && <p className="problem">{error}</p>}
      {data?.length === 0 && <p className="page-note">Nothing is waiting for you.</p>}
      {data?.map((ticket) => (
        <TicketCard
          key={`${ticket.id}:${ticket.version}`}
          ticket={ticket}
          onDone={(state) => {
            setNote(RESULT[state] ?? "");
            void reload();
          }}
        />
      ))}
    </>
  );
}

function TicketCard({ ticket, onDone }: { ticket: Ticket; onDone: (state: string) => void }) {
  const stepUp = useStepUp();
  const [approve, setApprove] = useState<boolean | null>(null);
  const [reason, setReason] = useState("");
  const [problem, setProblem] = useState("");
  const [busy, setBusy] = useState(false);

  async function vote() {
    setBusy(true);
    setProblem("");
    try {
      const receipt = await stepUp(async () => {
        const { challenge } = await api.post<{ challenge: string }>(`/api/staff/tickets/${ticket.id}/challenge`, { version: ticket.version });
        return api.post<{ state: string }>(`/api/staff/tickets/${ticket.id}/votes`, { challenge, approve, reasonCode: reason });
      });
      onDone(receipt.state);
    } catch (e) {
      if (!(e instanceof ApiError && e.code === "CANCELLED")) setProblem(problemText(e));
      setBusy(false);
    }
  }

  return (
    <article className="ticket">
      <header>
        <h2>{rupees(ticket.amountPaise)}</h2>
        <span>
          {ticket.id} for {ticket.orderId}
        </span>
        <span className="muted">Expires {dayTime(ticket.expiresAt)}</span>
      </header>
      <dl className="facts">
        <div>
          <dt>Why it's here</dt>
          <dd>{words(ticket.routeReason)}</dd>
        </div>
        <div>
          <dt>Customer's reason</dt>
          <dd>{words(ticket.reason)}</dd>
        </div>
        <div>
          <dt>Customer</dt>
          <dd>{ticket.customer}</dd>
        </div>
        <div>
          <dt>Delivered</dt>
          <dd>{ticket.deliveredAt ? dayTime(ticket.deliveredAt) : "Not delivered"}</dd>
        </div>
        <div>
          <dt>Refund goes to</dt>
          <dd>Original payment</dd>
        </div>
        <div>
          <dt>Approvals</dt>
          <dd>
            {ticket.votes} of {ticket.requiredVotes}
          </dd>
        </div>
      </dl>
      <div className="table-scroll">
        <table>
          <thead>
            <tr>
              <th>Item</th>
              <th>Warehouse evidence</th>
              <th className="num">Paid</th>
              <th className="num">Refunded before</th>
              <th className="num">This refund</th>
            </tr>
          </thead>
          <tbody>
            {ticket.lines.map((line) => (
              <tr key={line.title}>
                <td>{line.title}</td>
                <td>{line.category === "DIGITAL" ? (line.activated ? "Activated" : "Not activated") : words(line.evidence)}</td>
                <td className="num">{rupees(line.unitPaidPaise)}</td>
                <td className="num">{rupees(line.unitRefundedPaise)}</td>
                <td className="num">{rupees(line.amountPaise)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="decide">
        <fieldset>
          <legend>Decision</legend>
          <label>
            <input type="radio" name={ticket.id} checked={approve === true} onChange={() => (setApprove(true), setReason(""))} /> Approve
          </label>
          <label>
            <input type="radio" name={ticket.id} checked={approve === false} onChange={() => (setApprove(false), setReason(""))} /> Reject
          </label>
        </fieldset>
        {approve !== null && (
          <label>
            Reason
            <select value={reason} onChange={(e) => setReason(e.target.value)}>
              <option value="">Choose a reason</option>
              {(approve ? APPROVE : REJECT).map((r) => (
                <option key={r} value={r}>
                  {words(r)}
                </option>
              ))}
            </select>
          </label>
        )}
        <button className={approve === false ? "danger" : "primary"} disabled={approve === null || !reason || busy} onClick={vote}>
          {approve === false ? "Reject refund" : `Approve ${rupees(ticket.amountPaise)}`}
        </button>
      </div>
      {problem && (
        <p className="problem" role="alert">
          {problem}
        </p>
      )}
    </article>
  );
}
