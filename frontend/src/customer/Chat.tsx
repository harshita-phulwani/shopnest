import { type FormEvent, type Ref, useCallback, useEffect, useImperativeHandle, useMemo, useRef, useState } from "react";
import { ApiError, customerApi as api } from "../api";
import { day, rupees, title } from "../format";
import { type Key, type Translate, translator } from "../i18n";
import type { ChatEvent, ChatMessage, ChatReply, Locale, Order, Ui } from "../types";
import { RefundSlip } from "./RefundSlip";

export interface ChatHandle {
  refund: (orderId: string) => void;
}

type Entry = { id: number; from: "you"; text: string } | { id: number; from: "shop"; messages: ChatMessage[]; slip?: string };

interface Props {
  ref: Ref<ChatHandle>;
  locale: Locale;
  setLocale: (locale: Locale) => void;
  orders: Order[] | null;
  onChanged: () => Promise<void>;
  onSignedOut: () => void;
}

export function Chat({ ref, locale, setLocale, orders, onChanged, onSignedOut }: Props) {
  const t = useMemo(() => translator(locale), [locale]);
  const [entries, setEntries] = useState<Entry[]>([]);
  const [ui, setUi] = useState<Ui | null>(null);
  const [busy, setBusy] = useState(false);
  const [draft, setDraft] = useState("");
  const conversation = useRef<{ id: string | null; version: number }>({ id: null, version: 0 });
  const nextId = useRef(1);
  const running = useRef(false);
  const log = useRef<HTMLDivElement>(null);

  const add = useCallback((entry: { from: "you"; text: string } | { from: "shop"; messages: ChatMessage[]; slip?: string }) => {
    setEntries((all) => [...all, { ...entry, id: nextId.current++ } as Entry]);
  }, []);

  const post = useCallback(
    async (input: { text: string } | { event: ChatEvent }) => {
      const reply = await api.post<ChatReply>("/api/chat/turn", {
        ...(conversation.current.id ? { conversationId: conversation.current.id } : {}),
        version: conversation.current.version,
        turnId: crypto.randomUUID(),
        locale,
        ...input,
      });
      conversation.current = { id: reply.conversationId, version: reply.version };
      return reply;
    },
    [locale],
  );

  /** Runs one or more turns in order and shows the last reply. */
  const turn = useCallback(
    async (said: string | null, ...inputs: ({ text: string } | { event: ChatEvent })[]) => {
      if (running.current) return;
      running.current = true;
      setBusy(true);
      setUi(null);
      if (said) add({ from: "you", text: said });
      try {
        let reply: ChatReply | null = null;
        for (const input of inputs) reply = await post(input);
        if (!reply) return;
        if (reply.fallback) {
          add({ from: "shop", messages: [{ text: t("chatDown") }] });
          setUi({ type: "menu", options: ["status", "refund", "track"] });
          return;
        }
        if (reply.locale !== locale) setLocale(reply.locale);
        add({ from: "shop", messages: reply.messages, slip: reply.ui?.type === "quote" ? reply.ui.quoteRef : undefined });
        setUi(reply.ui);
      } catch (e) {
        const status = e instanceof ApiError ? e.status : 0;
        if (status === 401) return onSignedOut();
        if (status === 409) conversation.current = { id: null, version: 0 };
        add({ from: "shop", messages: [{ text: t(status === 409 ? "chatRestarted" : status === 429 ? "chatSlow" : "offline") }] });
        setUi({ type: "menu", options: ["status", "refund", "track", "policy", "human"] });
      } finally {
        running.current = false;
        setBusy(false);
      }
    },
    [add, locale, onSignedOut, post, setLocale, t],
  );

  const started = useRef(false);
  useEffect(() => {
    if (started.current) return;
    started.current = true;
    void turn(null, { event: { type: "start" } });
  }, [turn]);

  useEffect(() => {
    log.current?.scrollTo({ top: log.current.scrollHeight });
  }, [entries, ui, busy]);

  useImperativeHandle(ref, () => ({
    refund: (orderId) =>
      void turn(`${t("getRefund")}: ${orderId}`, { event: { type: "start" } }, { event: { type: "menu", value: "refund" } }, {
        event: { type: "order", value: orderId },
      }),
  }));

  function submit(event: FormEvent) {
    event.preventDefault();
    const text = draft.trim();
    if (!text || busy) return;
    setDraft("");
    void turn(text, { text });
  }

  const choose = (label: string, event: ChatEvent) => void turn(label, { event });
  const refundById = (rid: string) => orders?.flatMap((o) => o.refunds).find((r) => r.rid === rid);
  const lastSlip = entries.findLast((e) => e.from === "shop" && e.slip)?.id;

  return (
    <section className="chat" aria-label={t("support")}>
      <div className="chat-log" ref={log} role="log">
        {entries.map((entry) =>
          entry.from === "you" ? (
            <p key={entry.id} className="said">
              {entry.text}
            </p>
          ) : (
            <div key={entry.id} className="reply">
              {entry.messages.map((message, i) => (
                <div key={i}>
                  <p>{message.text}</p>
                  {message.citation && (
                    <p className="source">
                      {t("policy", {
                        doc: message.citation.document,
                        section: message.citation.section,
                        version: message.citation.version,
                      })}
                    </p>
                  )}
                </div>
              ))}
              {entry.slip && (
                <RefundSlip
                  active={entry.id === lastSlip}
                  quoteRef={entry.slip}
                  locale={locale}
                  latest={refundById}
                  onConfirmed={() => {
                    setUi(null);
                    void onChanged();
                  }}
                  onNewSlip={() => choose(t("slipNew"), { type: "menu", value: "refund" })}
                  onChangeAmount={() => setUi({ type: "amount" })}
                />
              )}
            </div>
          ),
        )}
        {busy && <p className="muted">{t("thinking")}</p>}
        {!busy && ui && <Choices key={entries.length + ui.type} ui={ui} locale={locale} t={t} choose={choose} />}
      </div>
      <form className="composer" onSubmit={submit}>
        <label className="visually-hidden" htmlFor="message">
          {t("write")}
        </label>
        <input id="message" value={draft} onChange={(e) => setDraft(e.target.value)} placeholder={t("write")} maxLength={2000} autoComplete="off" />
        <button className="primary" disabled={busy || !draft.trim()}>
          {t("send")}
        </button>
        <button type="button" className="link composer-human" disabled={busy} onClick={() => choose(t("human"), { type: "human" })}>
          {t("human")}
        </button>
      </form>
    </section>
  );
}

interface ChoicesProps {
  ui: Ui;
  locale: Locale;
  t: Translate;
  choose: (label: string, event: ChatEvent) => void;
}

function Choices({ ui, locale, t, choose }: ChoicesProps) {
  const [picked, setPicked] = useState<string[]>([]);
  const [amount, setAmount] = useState("");
  switch (ui.type) {
    case "menu":
      return (
        <div className="choices">
          {ui.options.map((o) => (
            <button key={o} onClick={() => choose(t(`menu_${o}` as Key), o === "human" ? { type: "human" } : { type: "menu", value: o })}>
              {t(`menu_${o}` as Key)}
            </button>
          ))}
        </div>
      );
    case "topics":
      return (
        <div className="choices">
          {ui.options.map((o) => (
            <button key={o} onClick={() => choose(t(`topic_${o}` as Key), { type: "topic", value: o })}>
              {t(`topic_${o}` as Key)}
            </button>
          ))}
        </div>
      );
    case "reasons":
      return (
        <div className="choices">
          {[...ui.options]
            .sort((a, b) => Number(b === ui.suggested) - Number(a === ui.suggested))
            .map((o) => (
              <button key={o} onClick={() => choose(t(`reason_${o}` as Key), { type: "reason", value: o })}>
                {t(`reason_${o}` as Key)}
              </button>
            ))}
        </div>
      );
    case "orders":
      return (
        <div className="choices choices-list">
          {ui.options.map((o) => (
            <button key={o.id} onClick={() => choose(`${o.id}, ${title(o, locale)}`, { type: "order", value: o.id })}>
              <span>
                {title(o, locale)}
                {o.more > 0 && ` +${o.more} ${t("more")}`}
              </span>
              <span className="muted">
                {o.id}, {t(`status_${o.status}`).toLowerCase()}, {day(o.placedAt, locale)}
              </span>
              <span className="amount">{rupees(o.paidPaise)}</span>
            </button>
          ))}
        </div>
      );
    case "units":
      return (
        <fieldset className="choices choices-list">
          <legend className="visually-hidden">{t("getRefund")}</legend>
          {ui.options.map((u) => (
            <label key={u.alias}>
              <input
                type="checkbox"
                checked={picked.includes(u.alias)}
                onChange={(e) => setPicked((p) => (e.target.checked ? [...p, u.alias] : p.filter((x) => x !== u.alias)))}
              />
              <span>{title(u, locale)}</span>
              <span className="amount">{rupees(u.remainingPaise)}</span>
            </label>
          ))}
          <button
            className="primary"
            disabled={picked.length === 0}
            onClick={() =>
              choose(
                ui.options
                  .filter((u) => picked.includes(u.alias))
                  .map((u) => title(u, locale))
                  .join(", "),
                { type: "units", values: picked },
              )
            }
          >
            {t("continueWith")}
          </button>
        </fieldset>
      );
    case "order_actions":
      return (
        <div className="choices">
          <button onClick={() => choose(t("menu_refund"), { type: "menu", value: "refund" })}>{t("menu_refund")}</button>
          <button onClick={() => choose(t("menu_status"), { type: "menu", value: "status" })}>{t("menu_status")}</button>
        </div>
      );
    case "amount":
      return (
        <form
          className="amount-form"
          onSubmit={(e) => {
            e.preventDefault();
            choose(`₹${amount}`, { type: "amount", value: amount });
          }}
        >
          <label>
            {t("amountLabel")}
            <input inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value.trim())} aria-describedby="amount-hint" required maxLength={20} />
          </label>
          <span id="amount-hint" className="muted">
            {t("amountHint")}
          </span>
          <button className="primary">{t("amountSet")}</button>
        </form>
      );
    case "quote":
      return null;
  }
}
