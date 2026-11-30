package com.occlet.issuance.workflows;

import com.occlet.issuance.engine.PlannedStep;
import java.util.ArrayList;
import java.util.List;

/**
 * The planned progress entries of each physical journey, with their specification step IDs. Adding a
 * step is a change here plus workflow versioning once runs exist (design-amendments.md, A21).
 */
final class JourneyPlans {
    static final String REQUEST = "REQUEST";
    static final String CHECKS = "CHECKS";
    static final String CREATION = "CREATION";
    static final String PRODUCTION = "PRODUCTION";
    static final String DELIVERY = "DELIVERY";
    static final String ACTIVATION = "ACTIVATION";
    static final String CASE = "CASE";
    static final String CHANGE = "CHANGE";
    static final String SWEEP = "SWEEP";

    // Shared stage steps (spec 26 to 45)
    static final String ADD_TO_BATCH = "addToBatch";
    static final String PREPARE_PRINT_DATA = "preparePrintData";
    static final String SUBMIT_TO_BUREAU = "submitToBureau";
    static final String AWAIT_BUREAU_RECEIPT = "awaitBureauReceipt";
    static final String MAKE_CARD = "makeCard";
    static final String QUALITY_CHECK = "qualityCheck";
    static final String PACK_CARD = "packCard";
    static final String RECONCILE_BATCH = "reconcileBatch";
    static final String DISPATCH_CARD = "dispatchCard";
    static final String NOTIFY_TRACKING = "notifyTracking";
    static final String TRACK_SHIPMENT = "trackShipment";
    static final String CONFIRM_HANDOVER = "confirmHandover";
    static final String HANDLE_FAILED_DELIVERY = "handleFailedDelivery";
    static final String START_ACTIVATION = "startActivation";
    static final String VERIFY_CUSTOMER = "verifyCustomer";
    static final String SET_PIN = "setPin";
    static final String ACTIVATE_CARD = "activateCard";
    static final String SYNC_NETWORK = "syncNetwork";
    static final String OFFER_CONTROLS = "offerControls";
    static final String FOLLOW_UP_ACTIVATION = "followUpActivation";

    // Undo steps
    static final String RELEASE_APPLICATION = "releaseApplication";
    static final String CLOSE_CARD_ACCOUNT = "closeCardAccount";
    static final String REVERSE_FEE = "reverseFee";
    static final String RELEASE_CARD = "releaseCard";

    private JourneyPlans() {}

    static List<PlannedStep> production(String parent) {
        return under(parent, List.of(
                PlannedStep.of(ADD_TO_BATCH, "26", PRODUCTION),
                PlannedStep.of(PREPARE_PRINT_DATA, "27", PRODUCTION),
                PlannedStep.of(SUBMIT_TO_BUREAU, "28", PRODUCTION),
                PlannedStep.of(AWAIT_BUREAU_RECEIPT, "29", PRODUCTION),
                PlannedStep.of(MAKE_CARD, "30", PRODUCTION),
                PlannedStep.of(QUALITY_CHECK, "31", PRODUCTION),
                PlannedStep.of(PACK_CARD, "32", PRODUCTION),
                PlannedStep.of(RECONCILE_BATCH, "33", PRODUCTION)));
    }

    static List<PlannedStep> delivery(String parent) {
        return under(parent, List.of(
                PlannedStep.of(DISPATCH_CARD, "34", DELIVERY),
                PlannedStep.of(NOTIFY_TRACKING, "35", DELIVERY),
                PlannedStep.of(TRACK_SHIPMENT, "36", DELIVERY),
                PlannedStep.of(CONFIRM_HANDOVER, "37", DELIVERY),
                PlannedStep.of(HANDLE_FAILED_DELIVERY, "38", DELIVERY)));
    }

    /** Steps 39 to 44, plus 45 when the journey has no follow-up step of its own. */
    static List<PlannedStep> activation(String parent, boolean withFollowUp) {
        List<PlannedStep> steps = new ArrayList<>(List.of(
                PlannedStep.of(START_ACTIVATION, "39", ACTIVATION),
                PlannedStep.of(VERIFY_CUSTOMER, "40", ACTIVATION),
                PlannedStep.of(SET_PIN, "41", ACTIVATION),
                PlannedStep.of(ACTIVATE_CARD, "42", ACTIVATION),
                PlannedStep.of(SYNC_NETWORK, "43", ACTIVATION),
                PlannedStep.of(OFFER_CONTROLS, "44", ACTIVATION)));
        if (withFollowUp) {
            steps.add(PlannedStep.of(FOLLOW_UP_ACTIVATION, "45", ACTIVATION));
        }
        return under(parent, steps);
    }

    static List<PlannedStep> issue() {
        List<PlannedStep> plan = new ArrayList<>(List.of(
                PlannedStep.of("requestReceived", "1", REQUEST),
                PlannedStep.of("identifyCustomer", "2", REQUEST),
                PlannedStep.of("chooseCard", "3", REQUEST),
                PlannedStep.of("discloseTerms", "4", REQUEST),
                PlannedStep.of("captureDetails", "5", REQUEST),
                PlannedStep.of("takeConsent", "6", REQUEST),
                PlannedStep.of("collectDocuments", "7", REQUEST),
                PlannedStep.of("acknowledgeRequest", "8", REQUEST),
                PlannedStep.of("checkCompleteness", "9", CHECKS),
                PlannedStep.of("checkDuplicates", "10", CHECKS),
                PlannedStep.of("checkAccount", "11", CHECKS),
                PlannedStep.of("checkKyc", "12", CHECKS),
                PlannedStep.of("screenSanctions", "13", CHECKS),
                PlannedStep.of("checkFraud", "14", CHECKS),
                PlannedStep.of("assessCredit", "15", CHECKS),
                PlannedStep.of("manualReview", "16", CHECKS),
                PlannedStep.of("informDecision", "17", CHECKS),
                PlannedStep.of("setUpAccountLink", "18", CREATION),
                PlannedStep.of("decideCharges", "19", CREATION),
                PlannedStep.of("reserveCardNumber", "20", CREATION),
                PlannedStep.of("setCardAttributes", "21", CREATION),
                PlannedStep.of("createSecurityValues", "22", CREATION),
                PlannedStep.of("createCardRecord", "23", CREATION),
                PlannedStep.of("setDefaultControls", "24", CREATION),
                PlannedStep.of("setUpGreenPin", "25", CREATION)));
        plan.addAll(production(null));
        plan.addAll(delivery(null));
        plan.addAll(activation(null, true));
        plan.add(PlannedStep.of("firstUse", "46", ACTIVATION));
        plan.add(PlannedStep.of("closeRequest", "47", ACTIVATION));
        return plan;
    }

    static List<PlannedStep> recovery() {
        return List.of(
                PlannedStep.of("openCase", "C1", CASE),
                PlannedStep.of("verifyReporter", "C2", CASE),
                PlannedStep.of("classifyProblem", "C3", CASE),
                PlannedStep.of("protectCard", "C4", CASE),
                PlannedStep.of("syncChannels", "C5", CASE),
                PlannedStep.of("confirmToCustomer", "C6", CASE),
                PlannedStep.of("reviewTransactions", "C7", CASE),
                PlannedStep.of("unlockFoundCard", "C8", CASE),
                PlannedStep.of("recoverPin", "C9", CASE),
                PlannedStep.of("handleCapturedCard", "C10", CASE),
                PlannedStep.of("chooseNextJourney", "C11", CASE),
                PlannedStep.of("closeCase", "C12", CASE));
    }

    static List<PlannedStep> replacement() {
        List<PlannedStep> plan = new ArrayList<>(List.of(
                PlannedStep.of("openReplacement", "P1", CHANGE),
                PlannedStep.of("verifyIdentity", "P2", CHANGE),
                PlannedStep.of("confirmNotAtRisk", "P3", CHANGE),
                PlannedStep.of("checkEligibility", "P4", CHANGE),
                PlannedStep.of("confirmAddress", "P5", CHANGE),
                PlannedStep.of("consentToFee", "P6", CHANGE),
                PlannedStep.of("createReplacementRecord", "P7", CREATION),
                PlannedStep.of("securityAndControls", "P8", CREATION),
                PlannedStep.of("setOldCardInterim", "P9", CREATION),
                PlannedStep.of("production", "P10", PRODUCTION)));
        plan.addAll(production("P10"));
        plan.add(PlannedStep.of("delivery", "P11", DELIVERY));
        plan.addAll(delivery("P11"));
        plan.add(PlannedStep.of("activation", "P12", ACTIVATION));
        plan.addAll(activation("P12", true));
        plan.add(PlannedStep.of("retireOldCard", "P13", ACTIVATION));
        plan.add(PlannedStep.of("updateLinkedServicesAndClose", "P14", ACTIVATION));
        return plan;
    }

    static List<PlannedStep> reissue() {
        List<PlannedStep> plan = new ArrayList<>(List.of(
                PlannedStep.of("openReissue", "I1", CHANGE),
                PlannedStep.of("verifyIdentity", "I2", CHANGE),
                PlannedStep.of("confirmOldCardState", "I3", CHANGE),
                PlannedStep.of("takeConsent", "I4", CHANGE),
                PlannedStep.of("checkEligibilityAndFraud", "I5", CHANGE),
                PlannedStep.of("confirmDetails", "I6", CHANGE),
                PlannedStep.of("decideCharges", "I7", CHANGE),
                PlannedStep.of("createNewCard", "I8", CREATION),
                PlannedStep.of("linkAndCarryOver", "I9", CREATION),
                PlannedStep.of("setControls", "I10", CREATION),
                PlannedStep.of("production", "I11", PRODUCTION)));
        plan.addAll(production("I11"));
        plan.add(PlannedStep.of("delivery", "I12", DELIVERY));
        plan.addAll(delivery("I12"));
        plan.add(PlannedStep.of("activation", "I13", ACTIVATION));
        plan.addAll(activation("I13", true));
        plan.add(PlannedStep.of("closeOldCard", "I14", ACTIVATION));
        plan.add(PlannedStep.of("closeRequest", "I15", ACTIVATION));
        return plan;
    }

    static List<PlannedStep> renewal() {
        List<PlannedStep> plan = new ArrayList<>(List.of(
                PlannedStep.of("renewalFound", "N1", CHANGE),
                PlannedStep.of("checkEligibility", "N2", CHANGE),
                PlannedStep.of("chooseProduct", "N3", CHANGE),
                PlannedStep.of("offerToDecline", "N4", CHANGE),
                PlannedStep.of("confirmAddress", "N5", CHANGE),
                PlannedStep.of("decideCharges", "N6", CHANGE),
                PlannedStep.of("createRenewedCard", "N7", CREATION),
                PlannedStep.of("setControls", "N8", CREATION),
                PlannedStep.of("production", "N9", PRODUCTION)));
        plan.addAll(production("N9"));
        plan.add(PlannedStep.of("delivery", "N10", DELIVERY));
        plan.addAll(delivery("N10"));
        plan.add(PlannedStep.of("activation", "N11", ACTIVATION));
        plan.addAll(activation("N11", false));
        plan.add(PlannedStep.of("retireOldCard", "N12", ACTIVATION));
        plan.add(PlannedStep.of("followUp", "N13", ACTIVATION));
        plan.add(PlannedStep.of("updateLinkedServicesAndClose", "N14", ACTIVATION));
        return plan;
    }

    static List<PlannedStep> sweep() {
        return List.of(
                PlannedStep.of("findExpiringCards", "N1", SWEEP),
                PlannedStep.of("startRenewals", "N1", SWEEP));
    }

    private static List<PlannedStep> under(String parent, List<PlannedStep> steps) {
        return parent == null ? steps : steps.stream().map(step -> step.under(parent)).toList();
    }
}
