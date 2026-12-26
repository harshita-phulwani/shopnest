import { type FormEvent, useState } from "react";
import { ApiError, staffApi as api } from "../api";
import { rupees } from "../format";
import { useStepUp } from "./StaffApp";
import { problemText, type Release, type ReleaseRow, words } from "./staff";
import { useLoad } from "./useLoad";

/** The new release is a copy of the active one with new limits, and with the customer text kept in step. */
export function withLimits(from: Release, version: string, directRupees: number, windowDays: number): Release {
  const oldLimit = rupees(from.rules.directPaise);
  const directPaise = directRupees * 100;
  return {
    version,
    rules: { ...from.rules, directPaise, returnWindowDays: windowDays },
    sections: from.sections.map((s) => ({
      ...s,
      text: Object.fromEntries(
        Object.entries(s.text).map(([locale, text]) => [
          locale,
          s.id === "refunds.review"
            ? text.replaceAll(oldLimit, rupees(directPaise))
            : s.id === "returns.window"
              ? text.replaceAll(String(from.rules.returnWindowDays), String(windowDays))
              : text,
        ]),
      ),
    })),
  };
}

export function PolicyPage() {
  const stepUp = useStepUp();
  const { data, error, reload } = useLoad<ReleaseRow[]>("/api/staff/policy/releases");
  const [note, setNote] = useState("");
  const [problem, setProblem] = useState("");
  const active = data?.find((r) => r.state === "ACTIVE");

  async function run(action: () => Promise<string>) {
    setNote("");
    setProblem("");
    try {
      setNote(await stepUp(action));
      await reload();
    } catch (e) {
      if (!(e instanceof ApiError && e.code === "CANCELLED")) setProblem(problemText(e));
    }
  }

  function stage(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!active) return;
    const form = new FormData(event.currentTarget);
    const release = withLimits(active.release, String(form.get("version")), Number(form.get("direct")), Number(form.get("days")));
    void run(async () => {
      await api.post("/api/staff/policy/releases", release);
      return `${release.version} is staged. It takes effect after two different people approve it.`;
    });
  }

  return (
    <>
      <h1>Policy</h1>
      <p className="lead">A release needs two people. Activating one closes every refund that hasn't been sent, so customers confirm again under the new rules.</p>
      {note && (
        <p className="notice" role="status">
          {note}
        </p>
      )}
      {(problem || error) && (
        <p className="problem" role="alert">
          {problem || error}
        </p>
      )}
      <div className="table-scroll">
        <table>
          <thead>
            <tr>
              <th>Version</th>
              <th>State</th>
              <th className="num">Direct limit</th>
              <th className="num">24-hour cap</th>
              <th className="num">Return window</th>
              <th>Approved by</th>
              <th>
                <span className="visually-hidden">Action</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {data?.map((r) => (
              <tr key={r.version}>
                <td>{r.version}</td>
                <td>{words(r.state)}</td>
                <td className="num">{rupees(r.release.rules.directPaise)}</td>
                <td className="num">{rupees(r.release.rules.capPaise)}</td>
                <td className="num">{r.release.rules.returnWindowDays} days</td>
                <td>{r.approvedBy.map(words).join(", ") || (r.state === "STAGED" ? "Nobody yet" : "Shipped with the app")}</td>
                <td>
                  {r.state === "STAGED" && (
                    <button
                      onClick={() =>
                        run(async () => {
                          const { activated } = await api.post<{ activated: boolean }>(`/api/staff/policy/releases/${r.version}/approve`, { digest: r.digest });
                          return activated ? `${r.version} is now active.` : `Your approval of ${r.version} is recorded. One more person is needed.`;
                        })
                      }
                    >
                      Approve release
                    </button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {active && (
        <section>
          <h2>New release</h2>
          <form className="inline-form" onSubmit={stage} key={active.version}>
            <label>
              Version
              <input name="version" placeholder="v3.0" pattern="v[0-9]{1,3}\.[0-9]{1,3}" required />
            </label>
            <label>
              Direct limit, ₹
              <input name="direct" type="number" min="0" max="5000" defaultValue={active.release.rules.directPaise / 100} required />
            </label>
            <label>
              Return window, days
              <input name="days" type="number" min="1" max="365" defaultValue={active.release.rules.returnWindowDays} required />
            </label>
            <button>Stage release</button>
          </form>
        </section>
      )}
    </>
  );
}
