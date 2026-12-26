import { useState } from "react";
import { customerApi as api } from "../api";
import { day, rupees, title } from "../format";
import { translator } from "../i18n";
import type { Locale, Order, Outcome } from "../types";
import { RefundProgress } from "./RefundProgress";

interface Props {
  orders: Order[] | null;
  failed: boolean;
  locale: Locale;
  onRetry: () => void;
  onChanged: () => Promise<void>;
  onRefund: (orderId: string) => void;
}

export function Orders({ orders, failed, locale, onRetry, onChanged, onRefund }: Props) {
  const t = translator(locale);
  return (
    <section className="orders" aria-label={t("orders")}>
      <h1>{t("orders")}</h1>
      {failed && (
        <p className="problem" role="alert">
          {t("loadFailed")} <button onClick={onRetry}>{t("retry")}</button>
        </p>
      )}
      {!orders && !failed && <p className="page-note">{t("loading")}</p>}
      {orders?.length === 0 && <p className="page-note">{t("noOrders")}</p>}
      <ul>
        {orders?.map((order) => (
          <OrderRow key={order.id} order={order} locale={locale} onChanged={onChanged} onRefund={onRefund} />
        ))}
      </ul>
    </section>
  );
}

type RowProps = Pick<Props, "locale" | "onChanged" | "onRefund"> & { order: Order };

function OrderRow({ order, locale, onChanged, onRefund }: RowProps) {
  const t = translator(locale);
  const [note, setNote] = useState<string | null>(null);
  const refund = order.refunds[0];
  const open = refund && !["ISSUED", "REJECTED", "CANCELLED", "FAILED"].includes(refund.status);
  const items = order.units.filter((u) => u.category !== "FREIGHT");
  const canAsk = !open && order.refundedPaise < order.paidPaise && (order.status === "DELIVERED" || order.status === "CANCELLED");

  async function withdraw(rid: string) {
    try {
      const outcome = await api.post<Outcome>(`/api/refunds/${rid}/withdraw`);
      setNote(t(outcome.code === "WITHDRAWN" ? "withdrawn" : "tooLate"));
      await onChanged();
    } catch {
      setNote(t("offline"));
    }
  }

  return (
    <li className="order">
      <div className="order-head">
        <span className={`dot dot-${order.status.toLowerCase()}`} aria-hidden="true" />
        <strong>{t(`status_${order.status}`)}</strong>
        <span className="muted">{day(order.deliveredAt ?? order.lastUpdateAt, locale)}</span>
        <span className="order-id">{order.id}</span>
      </div>
      <p className="order-items">{items.map((u) => title(u, locale)).join(", ")}</p>
      <div className="order-foot">
        <span>
          {t("paid")} <span className="amount">{rupees(order.paidPaise)}</span>
          {order.refundedPaise > 0 && (
            <>
              , {t("refunded").toLowerCase()} <span className="amount">{rupees(order.refundedPaise)}</span>
            </>
          )}
        </span>
        {canAsk && (
          <button className="link" onClick={() => onRefund(order.id)}>
            {t("getRefund")}
          </button>
        )}
      </div>
      {refund && (
        <div className="order-refund">
          <RefundProgress refund={refund} locale={locale} />
          {refund.canWithdraw && (
            <button className="link" onClick={() => withdraw(refund.rid)}>
              {t("withdraw")}
            </button>
          )}
        </div>
      )}
      {note && (
        <p className="muted" role="status">
          {note}
        </p>
      )}
    </li>
  );
}
