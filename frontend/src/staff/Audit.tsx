import { type FormEvent, useState } from "react";
import { dayTime } from "../format";
import { type AuditRow, words } from "./staff";
import { useLoad } from "./useLoad";

export function Audit() {
  const [ref, setRef] = useState("");
  const { data, error } = useLoad<AuditRow[]>(`/api/staff/audit?ref=${encodeURIComponent(ref)}`);

  function search(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setRef(String(new FormData(event.currentTarget).get("ref")).trim());
  }

  return (
    <>
      <h1>Audit</h1>
      <p className="lead">Every tool call and decision, newest first. Records can be added but never edited, and looking at them is recorded too.</p>
      <form className="inline-form" onSubmit={search}>
        <label>
          Order or refund reference
          <input name="ref" placeholder="SN-10483" maxLength={40} />
        </label>
        <button>Show records</button>
      </form>
      {error && <p className="problem">{error}</p>}
      {data?.length === 0 && <p className="page-note">No records match that reference.</p>}
      {data && data.length > 0 && (
        <div className="table-scroll">
          <table className="audit">
            <thead>
              <tr>
                <th className="num">No.</th>
                <th>Time</th>
                <th>Who</th>
                <th>Action</th>
                <th>Result</th>
                <th>Order</th>
                <th>Refund</th>
                <th>Detail</th>
              </tr>
            </thead>
            <tbody>
              {data.map((r) => (
                <tr key={r.seq}>
                  <td className="num">{r.seq}</td>
                  <td>{dayTime(r.at)}</td>
                  <td>{r.actor}</td>
                  <td>
                    {r.action}
                    {r.phase === "START" && " (start)"}
                  </td>
                  <td>
                    {words(r.decision)}
                    {r.reason && <span className="muted"> {words(r.reason).toLowerCase()}</span>}
                  </td>
                  <td className="ref">{r.orderId}</td>
                  <td className="ref">{r.rid}</td>
                  <td>
                    {r.detail !== "{}" && (
                      <details>
                        <summary>Show</summary>
                        <pre>{JSON.stringify(JSON.parse(r.detail), null, 2)}</pre>
                      </details>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}
