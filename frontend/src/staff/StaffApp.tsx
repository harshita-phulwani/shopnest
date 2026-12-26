import { createContext, type FormEvent, useCallback, useContext, useEffect, useRef, useState } from "react";
import { Navigate, NavLink, Route, Routes } from "react-router-dom";
import { ApiError, staffApi as api } from "../api";
import { Approvals } from "./Approvals";
import { Audit } from "./Audit";
import { Cases } from "./Cases";
import { Operations } from "./Operations";
import { PolicyPage } from "./PolicyPage";
import { type Me, problemText } from "./staff";

/** Runs an action, asking for a one-time code first whenever the server says one is needed. */
type Guarded = <T>(action: () => Promise<T>) => Promise<T>;
const StepUp = createContext<Guarded>((action) => action());
export const useStepUp = () => useContext(StepUp);

const PAGES = [
  { path: "approvals", name: "Approvals", role: "APPROVER", page: <Approvals /> },
  { path: "cases", name: "Cases", role: "SUPPORT", page: <Cases /> },
  { path: "operations", name: "Operations", role: "OPS", page: <Operations /> },
  { path: "policy", name: "Policy", role: "POLICY", page: <PolicyPage /> },
  { path: "audit", name: "Audit", role: "AUDIT", page: <Audit /> },
];

export default function StaffApp() {
  const [me, setMe] = useState<Me | null | undefined>(undefined);

  const signedIn = useCallback((user: Me) => {
    api.setCsrf(user.csrfToken);
    setMe(user);
  }, []);

  useEffect(() => {
    document.title = "ShopNest staff";
    api.get<Me>("/api/staff/auth/me").then(signedIn, () => setMe(null));
  }, [signedIn]);

  if (me === undefined) return <p className="page-note">Loading…</p>;
  if (me === null) return <SignIn onSignedIn={signedIn} />;

  const pages = PAGES.filter((p) => me.roles.includes(p.role));
  return (
    <StepUpProvider>
      <div className="staff">
        <header className="staff-bar">
          <span className="brand">
            <img src="/icon.svg" alt="" width="28" height="28" /> ShopNest staff
          </span>
          <nav aria-label="Staff">
            {pages.map((p) => (
              <NavLink key={p.path} to={`/staff/${p.path}`}>
                {p.name}
              </NavLink>
            ))}
          </nav>
          <span className="who">{me.name}</span>
          <button className="quiet" onClick={() => api.post("/api/staff/auth/logout").finally(() => setMe(null))}>
            Sign out
          </button>
        </header>
        <main className="staff-main">
          <Routes>
            {pages.map((p) => (
              <Route key={p.path} path={p.path} element={p.page} />
            ))}
            <Route path="*" element={<Navigate to={`/staff/${pages[0]?.path ?? ""}`} replace />} />
          </Routes>
        </main>
      </div>
    </StepUpProvider>
  );
}

function SignIn({ onSignedIn }: { onSignedIn: (me: Me) => void }) {
  const [error, setError] = useState("");
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    setError("");
    try {
      onSignedIn(await api.post<Me>("/api/staff/auth/login", { username: form.get("username"), password: form.get("password") }));
    } catch (e) {
      setError(problemText(e));
    }
  }
  return (
    <main className="signin signin-staff">
      <form className="signin-form" onSubmit={submit}>
        <h1>ShopNest staff</h1>
        <p>Reviews, cases and payment controls.</p>
        <label>
          User name
          <input name="username" autoComplete="username" required />
        </label>
        <label>
          Password
          <input name="password" type="password" autoComplete="current-password" required />
        </label>
        {error && (
          <p className="problem" role="alert">
            {error}
          </p>
        )}
        <button className="primary">Sign in</button>
      </form>
    </main>
  );
}

function StepUpProvider({ children }: { children: React.ReactNode }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const waiting = useRef<{ resolve: () => void; reject: (e: unknown) => void } | null>(null);
  const [code, setCode] = useState("");
  const [error, setError] = useState("");

  const guarded: Guarded = useCallback(async (action) => {
    try {
      return await action();
    } catch (e) {
      if (!(e instanceof ApiError && e.code === "STEP_UP_REQUIRED")) throw e;
    }
    await new Promise<void>((resolve, reject) => {
      waiting.current = { resolve, reject };
      setCode("");
      setError("");
      dialog.current?.showModal();
    });
    return action();
  }, []);

  async function submit(event: FormEvent) {
    event.preventDefault();
    try {
      await api.post("/api/staff/auth/step-up", { code });
      waiting.current?.resolve();
      waiting.current = null;
      dialog.current?.close();
    } catch (e) {
      setError(problemText(e));
      setCode("");
    }
  }

  function closed() {
    waiting.current?.reject(new ApiError(0, "CANCELLED"));
    waiting.current = null;
  }

  return (
    <StepUp.Provider value={guarded}>
      {children}
      <dialog ref={dialog} className="stepup" onClose={closed} aria-labelledby="stepup-title">
        <form onSubmit={submit}>
          <h2 id="stepup-title">Confirm it's you</h2>
          <p>Enter the 6-digit code from your authenticator app. It covers your actions for the next 5 minutes.</p>
          <label>
            Code
            <input
              value={code}
              onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))}
              inputMode="numeric"
              autoComplete="one-time-code"
              pattern="[0-9]{6}"
              maxLength={6}
              required
              autoFocus
            />
          </label>
          {error && (
            <p className="problem" role="alert">
              {error}
            </p>
          )}
          <div className="slip-actions">
            <button className="primary">Confirm</button>
            <button type="button" onClick={() => dialog.current?.close()}>
              Cancel
            </button>
          </div>
        </form>
      </dialog>
    </StepUp.Provider>
  );
}
