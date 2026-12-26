package com.shopnest.order;

import com.shopnest.refund.Ledger;
import com.shopnest.refund.Ledger.OrderFacts;
import com.shopnest.refund.RefundService;
import com.shopnest.refund.RefundService.RefundView;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Read-only order views for the owner. The order note is not a field here, and the database role cannot read it. */
public class OrderViews {
    private final Ledger ledger;
    private final RefundService refunds;

    public OrderViews(Ledger ledger, RefundService refunds) {
        this.ledger = ledger;
        this.refunds = refunds;
    }

    public record Unit(String alias, String titleEn, String titleHi, String category, long netPaise, long refundedPaise,
                       long heldPaise) {}

    public record OrderView(String id, String status, Instant placedAt, Instant shippedAt, Instant deliveredAt,
                            Instant lastUpdateAt, long paidPaise, long refundedPaise, List<Unit> units, List<RefundView> refunds) {}

    public List<OrderView> list(String customerId) {
        return ledger.orders(customerId).stream().map(this::view).toList();
    }

    public Optional<OrderView> find(String customerId, String orderId) {
        return ledger.order(customerId, orderId).map(this::view);
    }

    private OrderView view(OrderFacts o) {
        List<Unit> units = ledger.units(o.id()).stream().map(u -> new Unit(u.alias(), u.titleEn(), u.titleHi(), u.category(),
                u.netPaise(), u.refundedPaise(), u.heldPaise())).toList();
        return new OrderView(o.id(), o.status(), o.placedAt(), o.shippedAt(), o.deliveredAt(), o.lastUpdateAt(), o.paidPaise(),
                o.refundedPaise(), units, refunds.forOrder(o.customerId(), o.id()));
    }
}
