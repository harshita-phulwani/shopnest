package com.shopnest.config;

import static com.shopnest.config.ShopnestProperties.require;

import com.shopnest.approval.ApprovalService;
import com.shopnest.approval.BusinessHours;
import com.shopnest.approval.TicketDesk;
import com.shopnest.audit.AuditService;
import com.shopnest.common.Tx;
import com.shopnest.policy.PolicyService;
import com.shopnest.refund.Ledger;
import com.shopnest.refund.QuoteService;
import com.shopnest.refund.RefundService;
import com.shopnest.refund.Routing;
import com.shopnest.refund.Settlement;
import com.shopnest.support.CaseService;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Services both processes share. */
@Configuration
class CoreConfig {
    @Bean
    Tx tx(PlatformTransactionManager manager) {
        return new Tx(manager);
    }

    @Bean
    AuditService auditService(JdbcTemplate db, ShopnestProperties p) {
        return new AuditService(db, require(p.keys().auditAlias(), "AUDIT_ALIAS_KEY"));
    }

    @Bean
    PolicyService policyService(JdbcTemplate db, Tx tx, AuditService audit, ShopnestProperties p) {
        return new PolicyService(db, tx, audit, require(p.keys().policySigning(), "POLICY_SIGNING_KEY"), p.limits());
    }

    @Bean
    ApplicationRunner installFirstPolicy(PolicyService policies) {
        return args -> policies.bootstrap(new ClassPathResource("policies/v2.8.json").getContentAsString(StandardCharsets.UTF_8));
    }

    @Bean
    CaseService caseService(JdbcTemplate db, Tx tx, AuditService audit) {
        return new CaseService(db, tx, audit);
    }

    @Bean
    Ledger ledger(JdbcTemplate db, AuditService audit) {
        return new Ledger(db, audit);
    }

    @Bean
    Routing routing(JdbcTemplate db, Ledger ledger) {
        return new Routing(db, ledger);
    }

    @Bean
    QuoteService quoteService(JdbcTemplate db, Tx tx, Ledger ledger, PolicyService policies, CaseService cases, Routing routing,
                              AuditService audit) {
        return new QuoteService(db, tx, ledger, policies, cases, routing, audit);
    }

    @Bean
    BusinessHours businessHours(ShopnestProperties p) {
        return new BusinessHours(p.support().holidays() == null ? Set.of() : Set.copyOf(p.support().holidays()));
    }

    @Bean
    TicketDesk ticketDesk(JdbcTemplate db, Ledger ledger) {
        return new TicketDesk(db, ledger);
    }

    @Bean
    RefundService refundService(JdbcTemplate db, Tx tx, Ledger ledger, QuoteService quotes, PolicyService policies, Routing routing,
                                TicketDesk tickets, BusinessHours hours, AuditService audit) {
        return new RefundService(db, tx, ledger, quotes, policies, routing, tickets, hours, audit);
    }

    @Bean
    ApprovalService approvalService(JdbcTemplate db, Tx tx, Ledger ledger, TicketDesk desk, RefundService refunds,
                                    PolicyService policies, AuditService audit) {
        return new ApprovalService(db, tx, ledger, desk, refunds, policies, audit);
    }

    @Bean
    Settlement settlement(JdbcTemplate db, Tx tx, Ledger ledger, CaseService cases, AuditService audit) {
        return new Settlement(db, tx, ledger, cases, audit);
    }
}
