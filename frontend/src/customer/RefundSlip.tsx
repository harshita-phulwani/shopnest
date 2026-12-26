import { useEffect, useRef, useState } from "react";
import { ApiError, customerApi as api } from "../api";
import { minutesLeft, rupees, title } from "../format";
import { type Key, translator } from "../i18n";
import type { Card, Locale, Outcome, Refund } from "../types";
import { RefundProgress } from "./RefundProgress";

interface Props {
  quoteRef: string;
  /** False once a newer slip exists. An unused older slip then disappears. */
  active: boolean;
  locale: Locale;
  /** The current refund for this order, once there is one. */
  latest: (rid: string) => Refund | undefined;
  onConfirmed: () => void;
  onNewSlip: () => void;
  onChangeAmount: () => void;
}

/**
 * The only place a refund can be requested. The slip comes straight from the backend, not through the
 * chatbot, and the button spends a one-time code that only this browser session was given.
 */
export function RefundSlip({ quoteRef, active, locale, latest, onConfirmed, onNewSlip, onChangeAmount }: Props) {
  const t = translator(locale);
  const [card, setCard] = useState<Card | null>(null);
  const [refund, setRefund] = useState<Refund | null>(null);
  const [problem, setProblem] = useState<Key | null>(null);
  const [busy, setBusy] = useState(false);
  const [now, setNow] = useState(() => Date.now());

  // Fetched once. Fetching again would replace the one-time code, so the slip keeps its first language.
  const requested = useRef(false);
  useEffect(() => {
    if (requested.current) return;
    requested.current = true;
    api
      .post<Card>(`/api/quotes/${quoteRef}/card?locale=${locale}`)
      .then(setCard, (e) => setProblem(e instanceof ApiError && e.status === 410 ? "slipExpired" : "offline"));
  }, [quoteRef, locale]);

  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 10_000);
    return () => clearInterval(timer);
  }, []);

  async function confirm() {
    if (!card) return;
    setBusy(true);
    setProblem(null);
    try {
      const { quoteRef, confirmationRef, idempotencyKey } = card;
      const outcome = await api.post<Outcome>("/api/refunds", { quoteRef, confirmationRef, idempotencyKey });
      if (outcome.refund) {
        setRefund(outcome.refund);
        onConfirmed();
      } else {
        setProblem(outcome.code === "PAUSED" ? "slipPaused" : outcome.code === "DENIED" ? "slipDenied" : "slipChanged");
      }
    } catch {
      setProblem("slipRetry"); // sending the same slip again returns the same refund
    } finally {
      setBusy(false);
    }
  }

  if (refund) {
    return (
      <div className="slip slip-torn">
        <RefundProgress refund={latest(refund.rid) ?? refund} locale={locale} />
      </div>
    );
  }
  if (!active) return null;
  if (!card) {
    return problem ? <SlipProblem text={t(problem)} action={t("slipNew")} onAction={onNewSlip} /> : <p className="muted">{t("loading")}</p>;
  }

  const minutes = minutesLeft(card.expiresAt, now);
  const expired = minutes === 0;
  const dead = expired || problem === "slipChanged" || problem === "slipDenied";
  return (
    <div className="slip" role="group" aria-label={t("slipTitle")}>
      <div className="slip-head">
        <h2>{t("slipTitle")}</h2>
        <span>{card.orderId}</span>
      </div>
      <dl className="slip-lines">
        {card.lines.map((line) => (
          <div key={line.alias}>
            <dt>{title(line, locale)}</dt>
            <dd>{rupees(line.amountPaise)}</dd>
          </div>
        ))}
      </dl>
      <p className="slip-total">
        <span>{t("slipTotal")}</span>
        <strong>{rupees(card.amountPaise)}</strong>
      </p>
      <dl className="slip-facts">
        <div>
          <dt>{t("slipTo")}</dt>
          <dd>{t("slipOriginal")}</dd>
        </div>
        <div>
          <dt>{t("slipReason")}</dt>
          <dd>{t(`reason_${card.reason}` as Key)}</dd>
        </div>
      </dl>
      {card.citation && (
        <blockquote>
          {card.citation.text}
          <cite>
            {t("policy", { doc: card.citation.document, section: card.citation.section, version: card.citation.version })}
          </cite>
        </blockquote>
      )}
      {card.mayNeedReview && <p className="slip-review">{t("slipReview")}</p>}
      {(problem || expired) && (
        <p className="problem" role="alert">
          {t(problem ?? "slipExpired")}
        </p>
      )}
      <div className="slip-actions">
        {dead ? (
          <button className="primary" onClick={onNewSlip}>
            {t("slipNew")}
          </button>
        ) : (
          <>
            <button className="primary" onClick={confirm} disabled={busy}>
              {t("slipConfirm", { amount: rupees(card.amountPaise) })}
            </button>
            <button onClick={onChangeAmount} disabled={busy}>
              {t("slipChange")}
            </button>
            <span className="muted">{t("slipExpires", { n: minutes })}</span>
          </>
        )}
      </div>
    </div>
  );
}

function SlipProblem({ text, action, onAction }: { text: string; action: string; onAction: () => void }) {
  return (
    <p className="problem" role="alert">
      {text} <button onClick={onAction}>{action}</button>
    </p>
  );
}
