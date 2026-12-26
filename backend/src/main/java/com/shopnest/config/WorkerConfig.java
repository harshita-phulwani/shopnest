package com.shopnest.config;

import com.shopnest.approval.ApprovalService;
import com.shopnest.audit.AuditExporter;
import com.shopnest.audit.AuditService;
import com.shopnest.common.Ids;
import com.shopnest.common.Tx;
import com.shopnest.gateway.GatewayClient;
import com.shopnest.gateway.HttpGatewayClient;
import com.shopnest.policy.PolicyService;
import com.shopnest.refund.Ledger;
import com.shopnest.refund.RefundService;
import com.shopnest.refund.RefundWorker;
import com.shopnest.refund.Routing;
import com.shopnest.refund.Settlement;
import java.nio.file.Path;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

/** The money-moving process. It has the gateway key and no public endpoint. */
@Configuration
@Profile("worker")
class WorkerConfig {
    private static final long SEND_LEASE_SECONDS = 60;

    @Bean
    GatewayClient gatewayClient(ShopnestProperties p) {
        return new HttpGatewayClient(p.gateway());
    }

    @Bean
    RefundWorker refundWorker(JdbcTemplate db, Tx tx, Ledger ledger, PolicyService policies, Routing routing, RefundService refunds,
                              ApprovalService approvals, Settlement settlement, GatewayClient gateway, AuditService audit) {
        return new RefundWorker(db, tx, ledger, policies, routing, refunds, approvals, settlement, gateway, audit, Ids.next("W"),
                SEND_LEASE_SECONDS);
    }

    @Bean
    AuditExporter auditExporter(JdbcTemplate db, Tx tx, ShopnestProperties p) {
        return new AuditExporter(db, tx, Path.of(p.auditExportDir()));
    }

    @Bean
    Jobs jobs(RefundWorker worker, ApprovalService approvals, AuditExporter exporter) {
        return new Jobs(worker, approvals, exporter);
    }

    static class Jobs {
        private final RefundWorker worker;
        private final ApprovalService approvals;
        private final AuditExporter exporter;

        Jobs(RefundWorker worker, ApprovalService approvals, AuditExporter exporter) {
            this.worker = worker;
            this.approvals = approvals;
            this.exporter = exporter;
        }

        @Scheduled(fixedDelay = 1_000)
        void dispatch() {
            worker.dispatchReady();
        }

        @Scheduled(fixedDelay = 5_000)
        void reconcile() {
            worker.reconcile();
        }

        @Scheduled(fixedDelay = 60_000)
        void tickets() {
            approvals.expireAndReassign();
        }

        @Scheduled(fixedDelay = 30_000)
        void export() {
            exporter.exportNext();
        }
    }
}
