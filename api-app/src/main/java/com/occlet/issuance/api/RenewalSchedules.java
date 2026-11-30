package com.occlet.issuance.api;

import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.RenewalSweepRequest;
import com.occlet.issuance.contracts.WorkflowTypes;
import com.occlet.issuance.engine.CardSearchAttributes;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.schedules.Schedule;
import io.temporal.client.schedules.ScheduleActionStartWorkflow;
import io.temporal.client.schedules.ScheduleAlreadyRunningException;
import io.temporal.client.schedules.ScheduleClient;
import io.temporal.client.schedules.ScheduleClientOptions;
import io.temporal.client.schedules.ScheduleOptions;
import io.temporal.client.schedules.SchedulePolicy;
import io.temporal.client.schedules.ScheduleSpec;
import io.temporal.client.schedules.ScheduleState;
import io.temporal.api.enums.v1.ScheduleOverlapPolicy;
import io.temporal.common.SearchAttributes;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;

/**
 * One renewal check schedule per tenant (spec N1: "run regularly with a set lead time"). It is
 * created **paused**, because the demo starts checks from the operator's "Run renewal check" button
 * (conflict K14). Unpausing it in the Temporal UI turns on the daily check. Overlapping runs are skipped.
 */
@Configuration
class RenewalSchedules {
    static final String DAILY_CRON = "0 3 * * *";
    private static final Logger LOG = LoggerFactory.getLogger(RenewalSchedules.class);

    private final IssuanceProperties properties;
    private final ScheduleClient schedules;

    RenewalSchedules(WorkflowClient client, IssuanceProperties properties) {
        this.properties = properties;
        this.schedules = ScheduleClient.newInstance(client.getWorkflowServiceStubs(),
                ScheduleClientOptions.newBuilder().setNamespace(client.getOptions().getNamespace()).build());
    }

    static String scheduleId(String tenant) {
        return "renewal-check-" + tenant;
    }

    @EventListener(ApplicationReadyEvent.class)
    void createMissingSchedules() {
        for (String tenant : properties.tenants().keySet()) {
            try {
                ensure(tenant);
            } catch (RuntimeException unavailable) {
                LOG.warn("Could not create renewal schedule {} yet: {}", scheduleId(tenant), unavailable.getMessage());
            }
        }
    }

    void trigger(String tenant) {
        ensure(tenant);
        schedules.getHandle(scheduleId(tenant)).trigger(ScheduleOverlapPolicy.SCHEDULE_OVERLAP_POLICY_SKIP);
    }

    void ensure(String tenant) {
        try {
            schedules.createSchedule(scheduleId(tenant), daily(tenant), ScheduleOptions.newBuilder().build());
            LOG.info("Created paused renewal schedule {}", scheduleId(tenant));
        } catch (ScheduleAlreadyRunningException exists) {
            // Already there, nothing to do.
        }
    }

    private Schedule daily(String tenant) {
        return Schedule.newBuilder()
                .setAction(ScheduleActionStartWorkflow.newBuilder()
                        .setWorkflowType(WorkflowTypes.RENEWAL_SWEEP)
                        .setArguments(new RenewalSweepRequest(tenant, "scheduled", DecisionMode.AUTOMATIC, 0,
                                properties.policyFor(tenant), null, 0, 0))
                        .setOptions(WorkflowOptions.newBuilder()
                                .setWorkflowId(WorkflowTypes.sweepWorkflowId(tenant, "scheduled"))
                                .setTaskQueue(properties.taskQueue())
                                .setTypedSearchAttributes(SearchAttributes.newBuilder()
                                        .set(CardSearchAttributes.TENANT_ID, tenant)
                                        .set(CardSearchAttributes.JOURNEY, "RENEWAL_SWEEP")
                                        .build())
                                .build())
                        .build())
                .setSpec(ScheduleSpec.newBuilder().setCronExpressions(List.of(DAILY_CRON)).build())
                .setPolicy(SchedulePolicy.newBuilder().setOverlap(ScheduleOverlapPolicy.SCHEDULE_OVERLAP_POLICY_SKIP).build())
                .setState(ScheduleState.newBuilder().setPaused(true)
                        .setNote("Paused for the demo: checks run from Run renewal check. Unpause for daily checks.").build())
                .build();
    }
}
