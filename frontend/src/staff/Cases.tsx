import { staffApi as api } from "../api";
import { dayTime } from "../format";
import { type SupportCase, words } from "./staff";
import { useLoad } from "./useLoad";

const KIND: Record<string, string> = {
  INTAKE: "Needs evidence",
  HANDOFF: "Wants a person",
  SECURITY: "Suspected attack",
  FINANCE: "Payment to check",
};
const LANGUAGE: Record<string, string> = { en: "English", hi: "Hindi", hinglish: "Hinglish" };

export function Cases() {
  const { data, error, reload } = useLoad<SupportCase[]>("/api/staff/cases");
  return (
    <>
      <h1>Cases</h1>
      <p className="lead">Verified facts only. What the customer typed is not stored, so ask them if you need more.</p>
      {error && <p className="problem">{error}</p>}
      {data?.length === 0 && <p className="page-note">There are no cases.</p>}
      {data && data.length > 0 && (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Case</th>
                <th>Type</th>
                <th>Detail</th>
                <th>Order</th>
                <th>Customer</th>
                <th>Language</th>
                <th>Opened</th>
                <th>State</th>
              </tr>
            </thead>
            <tbody>
              {data.map((c) => (
                <tr key={c.id}>
                  <td>{c.id}</td>
                  <td>{KIND[c.kind] ?? c.kind}</td>
                  <td>{words(c.reasonCode)}</td>
                  <td>{c.orderId || "None"}</td>
                  <td>{c.customer}</td>
                  <td>{LANGUAGE[c.locale] ?? c.locale}</td>
                  <td>{dayTime(c.createdAt)}</td>
                  <td>
                    {c.state === "OPEN" ? (
                      <button onClick={() => api.post(`/api/staff/cases/${c.id}/close`).finally(reload)}>Close case</button>
                    ) : (
                      "Closed"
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
