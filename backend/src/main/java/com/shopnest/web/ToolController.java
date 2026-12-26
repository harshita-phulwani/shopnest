package com.shopnest.web;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.order.OrderViews;
import com.shopnest.order.OrderViews.OrderView;
import com.shopnest.policy.Policy;
import com.shopnest.policy.Policy.Citation;
import com.shopnest.policy.PolicyService;
import com.shopnest.refund.QuoteService;
import com.shopnest.refund.QuoteService.Customer;
import com.shopnest.refund.RefundService;
import com.shopnest.refund.RefundService.RefundView;
import com.shopnest.support.CaseService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The tools the chatbot service can call. The customer comes from the verified principal, and a request
 * that tries to name one is rejected as an unknown field. There is deliberately no tool to confirm a
 * refund, approve a ticket or read a note.
 */
@RestController
@Profile("api")
@RequestMapping("/internal/tools")
class ToolController {
    private static final String ORDER_REF = "SN-[0-9]{5}";
    private final OrderViews orders;
    private final PolicyService policies;
    private final QuoteService quotes;
    private final RefundService refunds;
    private final CaseService cases;
    private final AuditService audit;

    ToolController(OrderViews orders, PolicyService policies, QuoteService quotes, RefundService refunds, CaseService cases,
                   AuditService audit) {
        this.orders = orders;
        this.policies = policies;
        this.quotes = quotes;
        this.refunds = refunds;
        this.cases = cases;
        this.audit = audit;
    }

    record Lookup(@Pattern(regexp = ORDER_REF) String orderRef) {}

    record Orders(String code, List<OrderView> orders) {}

    @PostMapping("/lookup_order")
    Orders lookup(@RequestAttribute(AuthFilter.TOOL_CUSTOMER) Customer customer, @Valid @RequestBody Lookup body) {
        return audit.tool(Actor.customer(customer.id()), "lookup_order", ref(body.orderRef()), () -> {
            if (body.orderRef() == null) {
                return new Orders("OK", orders.list(customer.id()));
            }
            return orders.find(customer.id(), body.orderRef()).map(o -> new Orders("OK", List.of(o)))
                    .orElse(new Orders("UNAVAILABLE", List.of()));
        }, Orders::code);
    }

    record Search(@NotNull @Pattern(regexp = "returns|refunds|digital|damaged|shipping|escalation") String topic,
                  @NotNull @Pattern(regexp = CustomerController.LOCALE) String locale) {}

    record Passages(String code, List<Citation> passages) {}

    @PostMapping("/search_policy")
    Passages search(@RequestAttribute(AuthFilter.TOOL_CUSTOMER) Customer customer, @Valid @RequestBody Search body) {
        return audit.tool(Actor.customer(customer.id()), "search_policy", Map.of("topic", body.topic(), "locale", body.locale()), () -> {
            try {
                return new Passages("OK", policies.search(body.topic(), body.locale()));
            } catch (Policy.Unavailable e) {
                return new Passages("REVIEW", List.of());
            }
        }, Passages::code);
    }

    record Prepare(@NotNull @Pattern(regexp = ORDER_REF) String orderRef,
                   @NotNull @Size(max = 20) List<@NotNull @Pattern(regexp = "[a-z0-9-]{1,20}") String> units,
                   @NotNull @Pattern(regexp = "CANCELLED|DAMAGED|WRONG_ITEM|CHANGED_MIND") String reason,
                   @Size(max = 20) String amount, @NotNull @Pattern(regexp = CustomerController.LOCALE) String locale) {}

    @PostMapping("/prepare_refund")
    QuoteService.Prepared prepare(@RequestAttribute(AuthFilter.TOOL_CUSTOMER) Customer customer, @Valid @RequestBody Prepare body) {
        return audit.tool(Actor.customer(customer.id()), "prepare_refund", Map.of("orderRef", body.orderRef(), "units", body.units(),
                "reason", body.reason(), "partial", body.amount() != null),
                () -> quotes.prepare(customer, body.orderRef(), body.units(), body.reason(), body.amount(), body.locale()),
                QuoteService.Prepared::code);
    }

    record Track(@Pattern(regexp = ORDER_REF) String orderRef) {}

    record Requests(String code, List<RefundView> refunds) {}

    @PostMapping("/track_refund")
    Requests track(@RequestAttribute(AuthFilter.TOOL_CUSTOMER) Customer customer, @Valid @RequestBody Track body) {
        return audit.tool(Actor.customer(customer.id()), "track_refund", ref(body.orderRef()),
                () -> new Requests("OK", body.orderRef() == null ? refunds.list(customer.id())
                        : refunds.forOrder(customer.id(), body.orderRef())), Requests::code);
    }

    record Handoff(@NotNull @Pattern(regexp = "HANDOFF|SECURITY") String kind,
                   @NotNull @Pattern(regexp = "[A-Z_]{3,40}") String reason,
                   @Pattern(regexp = ORDER_REF) String orderRef,
                   @NotNull @Pattern(regexp = CustomerController.LOCALE) String locale) {}

    record Handed(@NotBlank String caseRef) {}

    @PostMapping("/handoff")
    Handed handoff(@RequestAttribute(AuthFilter.TOOL_CUSTOMER) Customer customer, @Valid @RequestBody Handoff body) {
        return audit.tool(Actor.customer(customer.id()), "handoff", Map.of("kind", body.kind(), "reason", body.reason()), () -> {
            // Attach the order only if it really is this customer's.
            String order = body.orderRef() == null ? null
                    : orders.find(customer.id(), body.orderRef()).map(OrderView::id).orElse(null);
            return new Handed(cases.open(body.kind(), customer.id(), order, body.reason(), body.locale()));
        }, h -> "QUEUED");
    }

    private static Map<String, ?> ref(String orderRef) {
        return orderRef == null ? Map.of() : Map.of("orderRef", orderRef);
    }
}
