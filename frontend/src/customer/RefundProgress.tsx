import { dayTime, rupees } from "../format";
import { type Key, translator } from "../i18n";
import type { Locale, Refund, RefundStatus } from "../types";

/** How many steps are done. "Issued" is reached only by the ISSUED status, never by an approval. */
export function progress(status: RefundStatus, reviewed: boolean): { steps: Key[]; done: number } {
  const steps: Key[] = reviewed
    ? ["step_requested", "step_reviewed", "step_sent", "step_issued"]
    : ["step_requested", "step_sent", "step_issued"];
  const byStatus: Record<RefundStatus, Key | null> = {
    IN_REVIEW: "step_requested",
    APPROVED_PROCESSING: "step_reviewed",
    PROCESSING: reviewed ? "step_reviewed" : "step_requested",
    CHECKING: "step_sent",
    ISSUED: "step_issued",
    REJECTED: null,
    CANCELLED: null,
    FAILED: null,
  };
  const reached = byStatus[status];
  return { steps, done: reached ? steps.indexOf(reached) + 1 : 0 };
}

export function RefundProgress({ refund, locale }: { refund: Refund; locale: Locale }) {
  const t = translator(locale);
  const { steps, done } = progress(refund.status, refund.ticketRef !== null);
  return (
    <div className={`progress progress-${refund.status.toLowerCase()}`}>
      <p>
        <strong>{t(`refund_${refund.status}`)}</strong> <span className="amount">{rupees(refund.amountPaise)}</span>{" "}
        <span className="muted">{refund.rid}</span>
      </p>
      {done > 0 && (
        <ol>
          {steps.map((step, i) => (
            <li key={step} data-done={i < done} aria-current={i === done ? "step" : undefined}>
              {t(step)}
            </li>
          ))}
        </ol>
      )}
      {refund.nextReviewAt && (
        <p className="muted">
          {t("reviewsResume")} {dayTime(refund.nextReviewAt, locale)}
        </p>
      )}
    </div>
  );
}
