import { type FormEvent, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { ApiError, customerApi as api } from "../api";
import { type Key, translator } from "../i18n";
import type { Locale, Order } from "../types";
import { Chat, type ChatHandle } from "./Chat";
import { Orders } from "./Orders";

const LOCALES: [Locale, string][] = [
  ["en", "English"],
  ["hi", "हिन्दी"],
  ["hinglish", "Hinglish"],
];

interface Me {
  name: string;
  csrfToken: string;
}

const LIVE = new Set(["IN_REVIEW", "APPROVED_PROCESSING", "PROCESSING", "CHECKING"]);

export function CustomerApp() {
  const [me, setMe] = useState<Me | null | undefined>(undefined);
  const [locale, setLocale] = useState<Locale>("en");
  const t = useMemo(() => translator(locale), [locale]);

  const signedIn = useCallback((user: Me) => {
    api.setCsrf(user.csrfToken);
    setMe(user);
  }, []);

  useEffect(() => {
    api.get<Me>("/api/auth/me").then(signedIn, () => setMe(null));
  }, [signedIn]);

  useEffect(() => {
    document.documentElement.lang = locale === "hi" ? "hi" : "en";
  }, [locale]);

  const language = (
    <label className="language">
      <span className="visually-hidden">Language</span>
      <select value={locale} onChange={(e) => setLocale(e.target.value as Locale)}>
        {LOCALES.map(([id, name]) => (
          <option key={id} value={id}>
            {name}
          </option>
        ))}
      </select>
    </label>
  );

  if (me === undefined) return <p className="page-note">{t("loading")}</p>;
  if (me === null) return <SignIn onSignedIn={signedIn} locale={locale} language={language} />;
  return <Home me={me} locale={locale} setLocale={setLocale} language={language} onSignedOut={() => setMe(null)} />;
}

function SignIn({ onSignedIn, locale, language }: { onSignedIn: (me: Me) => void; locale: Locale; language: React.ReactNode }) {
  const t = translator(locale);
  const [error, setError] = useState<Key | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    setBusy(true);
    setError(null);
    try {
      onSignedIn(await api.post<Me>("/api/auth/login", { username: form.get("username"), password: form.get("password") }));
    } catch (e) {
      const status = e instanceof ApiError ? e.status : 0;
      setError(status === 401 || status === 400 ? "wrongCredentials" : status === 429 ? "tooMany" : "offline");
      setBusy(false);
    }
  }

  return (
    <main className="signin">
      <header className="signin-bar">
        <Brand />
        {language}
      </header>
      <form className="signin-form" onSubmit={submit}>
        <h1>{t("signInTitle")}</h1>
        <p>{t("signInLead")}</p>
        <label>
          {t("email")}
          <input name="username" type="email" autoComplete="username" required />
        </label>
        <label>
          {t("password")}
          <input name="password" type="password" autoComplete="current-password" required />
        </label>
        {error && (
          <p className="problem" role="alert">
            {t(error)}
          </p>
        )}
        <button className="primary" disabled={busy}>
          {t("signIn")}
        </button>
      </form>
    </main>
  );
}

function Brand() {
  return (
    <span className="brand">
      <img src="/icon.svg" alt="" width="28" height="28" /> ShopNest
    </span>
  );
}

interface HomeProps {
  me: Me;
  locale: Locale;
  setLocale: (locale: Locale) => void;
  language: React.ReactNode;
  onSignedOut: () => void;
}

function Home({ me, locale, setLocale, language, onSignedOut }: HomeProps) {
  const t = useMemo(() => translator(locale), [locale]);
  const [orders, setOrders] = useState<Order[] | null>(null);
  const [failed, setFailed] = useState(false);
  const [pane, setPane] = useState<"orders" | "support">("orders");
  const chat = useRef<ChatHandle>(null);

  const refresh = useCallback(async () => {
    try {
      setOrders(await api.get<Order[]>("/api/orders"));
      setFailed(false);
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) onSignedOut();
      else setFailed(true);
    }
  }, [onSignedOut]);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  // Follow requests that can still change. Nothing polls once everything is settled.
  const live = orders?.some((o) => o.refunds.some((r) => LIVE.has(r.status))) ?? false;
  useEffect(() => {
    if (!live) return;
    const timer = setInterval(() => void refresh(), 4000);
    return () => clearInterval(timer);
  }, [live, refresh]);

  async function signOut() {
    await api.post("/api/auth/logout").catch(() => undefined);
    onSignedOut();
  }

  return (
    <div className="home">
      <header className="topbar">
        <Brand />
        <nav className="pane-switch" aria-label="ShopNest">
          <button aria-pressed={pane === "orders"} onClick={() => setPane("orders")}>
            {t("orders")}
          </button>
          <button aria-pressed={pane === "support"} onClick={() => setPane("support")}>
            {t("support")}
          </button>
        </nav>
        <div className="topbar-end">
          {language}
          <span className="who">{me.name}</span>
          <button className="quiet" onClick={signOut}>
            {t("signOut")}
          </button>
        </div>
      </header>
      <div className="panes" data-pane={pane}>
        <Orders
          orders={orders}
          failed={failed}
          locale={locale}
          onRetry={refresh}
          onChanged={refresh}
          onRefund={(order) => {
            setPane("support");
            chat.current?.refund(order);
          }}
        />
        <Chat ref={chat} locale={locale} setLocale={setLocale} orders={orders} onChanged={refresh} onSignedOut={onSignedOut} />
      </div>
    </div>
  );
}
