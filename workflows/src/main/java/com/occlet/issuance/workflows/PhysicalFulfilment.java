package com.occlet.issuance.workflows;

import static com.occlet.issuance.workflows.JourneyPlans.ADD_TO_BATCH;
import static com.occlet.issuance.workflows.JourneyPlans.AWAIT_BUREAU_RECEIPT;
import static com.occlet.issuance.workflows.JourneyPlans.CONFIRM_HANDOVER;
import static com.occlet.issuance.workflows.JourneyPlans.DISPATCH_CARD;
import static com.occlet.issuance.workflows.JourneyPlans.HANDLE_FAILED_DELIVERY;
import static com.occlet.issuance.workflows.JourneyPlans.MAKE_CARD;
import static com.occlet.issuance.workflows.JourneyPlans.NOTIFY_TRACKING;
import static com.occlet.issuance.workflows.JourneyPlans.PACK_CARD;
import static com.occlet.issuance.workflows.JourneyPlans.PREPARE_PRINT_DATA;
import static com.occlet.issuance.workflows.JourneyPlans.QUALITY_CHECK;
import static com.occlet.issuance.workflows.JourneyPlans.RECONCILE_BATCH;
import static com.occlet.issuance.workflows.JourneyPlans.SUBMIT_TO_BUREAU;
import static com.occlet.issuance.workflows.JourneyPlans.TRACK_SHIPMENT;

import com.occlet.issuance.contracts.CardStatus;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.PartnerEvent;
import com.occlet.issuance.contracts.RequestStatus;
import com.occlet.issuance.contracts.ReviewAction;
import com.occlet.issuance.contracts.ReviewDecision;
import com.occlet.issuance.contracts.ReviewKind;
import com.occlet.issuance.engine.StepRunner;
import java.util.Set;

/**
 * Production (spec 26 to 33) then delivery (34 to 38), written once and used by issuance,
 * replacement, reissue and renewal. Bureau and courier answers arrive as partner events; each order
 * has its own reference, so an event for an earlier order is never mistaken for the current one.
 */
final class PhysicalFulfilment implements Fulfilment {
    private final JourneySupport j;
    private final String deliveryMethod;
    private final String addressRef;
    private final String parent;

    PhysicalFulfilment(JourneySupport journey, String deliveryMethod, String addressRef, String parentStep) {
        this.j = journey;
        this.deliveryMethod = deliveryMethod == null ? "COURIER" : deliveryMethod;
        this.addressRef = addressRef;
        this.parent = parentStep;
    }

    @Override
    public void fulfil() {
        String[] parents = parent == null ? new String[] {null, null} : parent.split(",");
        if (parents[0] != null) {
            j.steps.running(parents[0]);
        }
        produce();
        if (parents[0] != null) {
            j.steps.markDone(parents[0]);
            j.steps.running(parents[1]);
        }
        deliver();
        if (parents[0] != null) {
            j.steps.markDone(parents[1]);
        }
    }

    // ---------- production ----------

    private void produce() {
        StepRunner steps = j.steps;
        String batch = steps.auto(ADD_TO_BATCH, null, () -> j.writes.bureau(j.cmd(ADD_TO_BATCH).with("op", "ADD_TO_BATCH")));
        steps.fact("batchRef", batch);
        steps.note(ADD_TO_BATCH, batch);
        steps.autoRun(PREPARE_PRINT_DATA, null, () -> {
            j.heartbeating.preparePrintData(j.cmd(PREPARE_PRINT_DATA));
            j.cardStatus(PREPARE_PRINT_DATA, CardStatus.PERSONALIZED);
        });

        int attempt = 1;
        int spoiled = 0;
        while (true) {
            if (!steps.pastPointOfNoReturn()) {
                // Amendment A2: the marker comes before the call, because a timed-out submission may
                // still have placed the order. Cancellation is refused from here on.
                steps.throwIfCancelRequested();
                steps.markPointOfNoReturn();
            }
            String order = SUBMIT_TO_BUREAU + "-" + attempt;
            steps.attempt(SUBMIT_TO_BUREAU, attempt);
            steps.autoRun(SUBMIT_TO_BUREAU, null, () -> {
                j.writes.bureau(j.cmd(order).with("op", "SUBMIT"));
                j.cardStatus(order, CardStatus.IN_PRODUCTION);
            });
            steps.fact("bureauOrder", order);

            steps.attempt(AWAIT_BUREAU_RECEIPT, attempt);
            PartnerEvent receipt = j.awaitEvent(AWAIT_BUREAU_RECEIPT, order,
                    Set.of(PartnerEvent.BUREAU_ACCEPTED, PartnerEvent.BUREAU_REJECTED), "BUREAU");
            if (PartnerEvent.BUREAU_REJECTED.equals(receipt.type())) {
                steps.fail(AWAIT_BUREAU_RECEIPT, ErrorTypes.BUREAU_REJECTED);
                ReviewDecision decision = steps.decide(ReviewKind.BUREAU_REJECTED, AWAIT_BUREAU_RECEIPT,
                        ErrorTypes.BUREAU_REJECTED, receipt.detail(), ReviewKind.BUREAU_REJECTED.actions(), null);
                if (decision.action() == ReviewAction.CANCEL) {
                    throw new StepRunner.Stop(CardStatus.CLOSED, ErrorTypes.BUREAU_REJECTED, RequestStatus.CANCELLED);
                }
                steps.note(AWAIT_BUREAU_RECEIPT, "RESENT");
                attempt++;
                continue;
            }

            steps.attempt(MAKE_CARD, attempt);
            PartnerEvent made = j.awaitEvent(MAKE_CARD, order, Set.of(PartnerEvent.CARD_PRODUCED, PartnerEvent.QC_FAILED), "BUREAU");
            steps.attempt(QUALITY_CHECK, attempt);
            if (PartnerEvent.CARD_PRODUCED.equals(made.type())) {
                steps.recordDone(QUALITY_CHECK, spoiled == 0 ? "PASSED" : "PASSED_AFTER_REMAKE");
                break;
            }
            // Faulty cards are destroyed and logged, then remade (spec 31).
            spoiled++;
            int spoiledSoFar = spoiled;
            steps.fact("spoiledCards", String.valueOf(spoiled));
            steps.run(QUALITY_CHECK, null, () -> j.cardStatus(QUALITY_CHECK + "-" + spoiledSoFar, CardStatus.PRODUCTION_FAILED));
            steps.fail(QUALITY_CHECK, "QC_FAILED");
            if (spoiled > j.policy.maxRemakes()) {
                ReviewDecision decision = steps.decide(ReviewKind.PRODUCTION_FAILING, QUALITY_CHECK, ErrorTypes.PRODUCTION_FAILED,
                        "SPOILED_" + spoiled, ReviewKind.PRODUCTION_FAILING.actions(), null);
                if (decision.action() == ReviewAction.CANCEL) {
                    j.notifyCustomer(QUALITY_CHECK, "PRODUCTION_FAILED");
                    throw new StepRunner.Stop(CardStatus.CLOSED, ErrorTypes.PRODUCTION_FAILED, RequestStatus.CANCELLED);
                }
            }
            steps.note(QUALITY_CHECK, "REMAKE");
            attempt++;
        }

        steps.autoRun(PACK_CARD, null, () -> j.writes.bureau(j.cmd(PACK_CARD).with("op", "PACK")));
        steps.note(PACK_CARD, "NO_PIN_INCLUDED");
        String counts = steps.auto(RECONCILE_BATCH, null, () -> {
            String result = j.writes.bureau(j.cmd(RECONCILE_BATCH).with("op", "RECONCILE"));
            j.cardStatus(RECONCILE_BATCH, CardStatus.PRODUCED);
            return result;
        });
        steps.note(RECONCILE_BATCH, counts);
    }

    // ---------- delivery ----------

    private void deliver() {
        StepRunner steps = j.steps;
        int attempt = 1;
        String shipment = DISPATCH_CARD + "-1";
        String tracking = steps.auto(DISPATCH_CARD, null, () -> j.writes.courier(j.cmd(shipment)
                .with("op", "DISPATCH").with("deliveryMethod", deliveryMethod).with("addressRef", addressRef)));
        steps.fact("trackingRef", tracking);
        steps.fact("deliveryMethod", deliveryMethod);
        j.awaitEvent(DISPATCH_CARD, shipment, Set.of(PartnerEvent.DISPATCHED), "COURIER");
        steps.run(DISPATCH_CARD, null, () -> j.cardStatus(shipment, CardStatus.SHIPPED));
        steps.note(DISPATCH_CARD, tracking);
        // Tracking only: never the card number or a PIN (spec 35).
        j.notifyCustomer(NOTIFY_TRACKING, "CARD_DISPATCHED");

        String current = shipment;
        while (true) {
            steps.attempt(TRACK_SHIPMENT, attempt);
            PartnerEvent update = j.awaitEvent(TRACK_SHIPMENT, current,
                    Set.of(PartnerEvent.DELIVERED, PartnerEvent.DELIVERY_FAILED, PartnerEvent.RETURNED), "COURIER");
            if (PartnerEvent.DELIVERED.equals(update.type())) {
                steps.run(CONFIRM_HANDOVER, null, () -> j.cardStatus(CONFIRM_HANDOVER, CardStatus.DELIVERED));
                steps.note(CONFIRM_HANDOVER, "RECIPIENT_VERIFIED");
                if (attempt == 1) {
                    steps.skip(HANDLE_FAILED_DELIVERY, "NOT_NEEDED");
                } else {
                    steps.markDone(HANDLE_FAILED_DELIVERY);
                }
                return;
            }
            steps.running(HANDLE_FAILED_DELIVERY);
            steps.attempt(HANDLE_FAILED_DELIVERY, attempt);
            if (PartnerEvent.DELIVERY_FAILED.equals(update.type()) && attempt < j.policy.maxDeliveryAttempts()) {
                attempt++;
                String redispatch = HANDLE_FAILED_DELIVERY + "-" + attempt;
                steps.autoRun(HANDLE_FAILED_DELIVERY, null, () -> j.writes.courier(j.cmd(redispatch)
                        .with("op", "REDISPATCH").with("deliveryMethod", deliveryMethod).with("addressRef", addressRef)));
                steps.note(HANDLE_FAILED_DELIVERY, "REDISPATCHED");
                j.awaitEvent(HANDLE_FAILED_DELIVERY, redispatch, Set.of(PartnerEvent.DISPATCHED), "COURIER");
                steps.run(HANDLE_FAILED_DELIVERY, null, () -> j.cardStatus(redispatch, CardStatus.SHIPPED));
                current = redispatch;
                continue;
            }
            returned(current);
        }
    }

    /** Limited retries are used up or the card came back: hold it securely, then destroy it (spec 38). */
    private void returned(String shipment) {
        StepRunner steps = j.steps;
        steps.run(HANDLE_FAILED_DELIVERY, null, () -> j.cardStatus(shipment + "-returned", CardStatus.RETURNED));
        steps.note(HANDLE_FAILED_DELIVERY, "HELD_SECURELY");
        steps.waitFor(HANDLE_FAILED_DELIVERY, j.seconds(j.policy.holdingPeriodSeconds()), () -> false, "SYSTEM");
        steps.run(HANDLE_FAILED_DELIVERY, null, () -> j.writes.courier(j.cmd(HANDLE_FAILED_DELIVERY + "-destroy")
                .with("op", "DESTROY")));
        steps.note(HANDLE_FAILED_DELIVERY, "DESTROYED");
        steps.fail(HANDLE_FAILED_DELIVERY, ErrorTypes.DELIVERY_FAILED);
        j.notifyCustomer(HANDLE_FAILED_DELIVERY, "DELIVERY_FAILED");
        throw new StepRunner.Stop(CardStatus.CLOSED, ErrorTypes.DELIVERY_FAILED, RequestStatus.CANCELLED);
    }
}
