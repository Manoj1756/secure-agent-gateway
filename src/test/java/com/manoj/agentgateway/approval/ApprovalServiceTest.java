package com.manoj.agentgateway.approval;

import com.manoj.agentgateway.config.GatewayProperties;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApprovalServiceTest {

    private final ApprovalService approvals = new ApprovalService(
            new GatewayProperties(true,
                    new GatewayProperties.RateLimit(30, 60),
                    new GatewayProperties.Audit(500),
                    new GatewayProperties.Approval(15)));

    @Test
    void createdApprovalStartsPending() {
        ApprovalService.ApprovalRequest request = approvals.create(
                "delete_record", "agent-1", Map.of("recordId", "42"));

        assertThat(request.status())
                .isEqualTo(ApprovalService.Status.PENDING);
        assertThat(approvals.list()).contains(request);
    }

    @Test
    void approveTransitionsOnceAndRecordsApprover() {
        ApprovalService.ApprovalRequest request = approvals.create(
                "delete_record", "agent-1", Map.of("recordId", "42"));

        var approved = approvals.approve(request.id(), "human-approver");

        assertThat(approved).isPresent();
        assertThat(approved.get().status())
                .isEqualTo(ApprovalService.Status.APPROVED);
        assertThat(approved.get().decidedBy()).isEqualTo("human-approver");
        // A second decision on the same request must not succeed.
        assertThat(approvals.approve(request.id(), "someone-else")).isEmpty();
        assertThat(approvals.reject(request.id(), "someone-else")).isEmpty();
    }

    @Test
    void rejectTransitionsToRejected() {
        ApprovalService.ApprovalRequest request = approvals.create(
                "delete_record", "agent-1", Map.of("recordId", "42"));

        var rejected = approvals.reject(request.id(), "human-approver");

        assertThat(rejected).isPresent();
        assertThat(rejected.get().status())
                .isEqualTo(ApprovalService.Status.REJECTED);
    }

    @Test
    void unknownApprovalCannotBeDecided() {
        assertThat(approvals.approve("does-not-exist", "human")).isEmpty();
        assertThat(approvals.find("does-not-exist")).isEmpty();
    }
}
