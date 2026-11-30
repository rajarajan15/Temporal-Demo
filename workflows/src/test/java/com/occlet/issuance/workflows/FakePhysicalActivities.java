package com.occlet.issuance.workflows;

import com.occlet.issuance.activities.api.PhysicalCardActivities;
import com.occlet.issuance.activities.api.StepCommand;
import com.occlet.issuance.contracts.CardInfo;
import com.occlet.issuance.contracts.CardRef;
import com.occlet.issuance.contracts.CheckResult;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.ExpiringPage;
import com.occlet.issuance.contracts.PhysicalCardRequest;
import io.temporal.failure.ApplicationFailure;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** In-memory partners for workflow tests. Records each call as "method:step" and fails on demand. */
final class FakePhysicalActivities implements PhysicalCardActivities {
    final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    /** Business failure by method name, or by "method:step". */
    final Map<String, String> business = new ConcurrentHashMap<>();
    final Map<String, String> outcomes = new ConcurrentHashMap<>(Map.of(
            "KYC", "APPROVED", "SANCTIONS", "CLEAR", "FRAUD", "LOW", "ELIGIBILITY", "ELIGIBLE", "ADDRESS", "VERIFIED",
            "CREDIT", "APPROVE"));
    volatile Long creditLimit = 300_000L;
    volatile List<String> missing = List.of();
    final Map<String, CardInfo> cards = new ConcurrentHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger();
    /** When set, the call "method:step" waits here until the test opens it. */
    volatile String holdOn;
    final CountDownLatch released = new CountDownLatch(1);
    final CountDownLatch held = new CountDownLatch(1);

    CardInfo addCard(String cardId, String status, String funding, String origin, Long expiresAt, boolean used) {
        CardInfo card = new CardInfo(cardId, status, funding, "PHYSICAL_" + funding + "_STANDARD", "customer-1", "account-1",
                origin, expiresAt, "SET", null, null, used, "DOMESTIC_ATM,DOMESTIC_POS", 1);
        cards.put(cardId, card);
        return card;
    }

    String status(String cardId) {
        return cards.get(cardId).status();
    }

    boolean called(String method, String stepPrefix) {
        return List.copyOf(calls).stream().anyMatch(c -> c.startsWith(method + ":" + stepPrefix));
    }

    List<String> methods() {
        return List.copyOf(calls).stream().map(c -> c.substring(0, c.indexOf(':'))).toList();
    }

    private void record(String method, String step) {
        calls.add(method + ":" + step);
        if ((method + ":" + step).equals(holdOn)) {
            held.countDown();
            try {
                released.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        String code = business.getOrDefault(method + ":" + step, business.get(method));
        if (code != null) {
            throw ApplicationFailure.newNonRetryableFailure(code, code);
        }
    }

    @Override
    public List<String> checkCompleteness(PhysicalCardRequest request) {
        record("checkCompleteness", "checkCompleteness");
        return missing;
    }

    @Override public void registerApplication(StepCommand c) { record("registerApplication", c.step()); }
    @Override public void releaseApplication(StepCommand c) { record("releaseApplication", c.step()); }
    @Override public void checkAccount(StepCommand c) { record("checkAccount", c.step()); }

    @Override
    public CheckResult runCheck(StepCommand c) {
        String check = c.param("check");
        record("runCheck", c.step() + "/" + check);
        return new CheckResult(outcomes.get(check), "CREDIT".equals(check) ? creditLimit : null);
    }

    @Override public String setUpAccount(StepCommand c) { record("setUpAccount", c.step()); return "acct-1"; }
    @Override public void closeAccount(StepCommand c) { record("closeAccount", c.step()); }

    @Override
    public long chargeFee(StepCommand c) {
        record("chargeFee", c.step());
        return Boolean.parseBoolean(c.param("waive")) ? 0 : Long.parseLong(c.param("amountMinor"));
    }

    @Override public void reverseFee(StepCommand c) { record("reverseFee", c.step()); }
    @Override public void settleFee(StepCommand c) { record("settleFee", c.step()); }

    @Override
    public CardRef createPhysicalCard(StepCommand c) {
        record("createPhysicalCard", c.step());
        String id = "card_NEW" + sequence.incrementAndGet();
        String funding = c.param("fundingType") == null ? "DEBIT" : c.param("fundingType");
        addCard(id, "CREATED", funding, c.scope().requestId(), null, false);
        return new CardRef(id, "tok_" + id);
    }

    @Override public void releaseCard(StepCommand c) { record("releaseCard", c.step()); }

    @Override
    public String cardOperation(StepCommand c) {
        String op = c.param("op");
        record("cardOperation", c.step() + "/" + op);
        CardInfo card = cards.get(c.cardId());
        if (card == null) {
            throw ApplicationFailure.newNonRetryableFailure(ErrorTypes.CARD_NOT_FOUND, ErrorTypes.CARD_NOT_FOUND);
        }
        String next = switch (op) {
            case "STATUS" -> c.param("status");
            case "ACTIVATE", "UNLOCK" -> {
                if ("UNLOCK".equals(op) && !"TEMP_LOCKED".equals(card.status())) {
                    throw ApplicationFailure.newNonRetryableFailure(ErrorTypes.INVALID_CARD_STATE, ErrorTypes.INVALID_CARD_STATE);
                }
                yield "ACTIVE";
            }
            case "LOCK" -> {
                if (!"ACTIVE".equals(card.status()) && !"TEMP_LOCKED".equals(card.status())) {
                    throw ApplicationFailure.newNonRetryableFailure(ErrorTypes.INVALID_CARD_STATE, ErrorTypes.INVALID_CARD_STATE);
                }
                yield "TEMP_LOCKED";
            }
            case "HOTLIST" -> "CLOSED".equals(card.status()) ? "CLOSED" : "BLOCKED";
            case "CLOSE" -> "CLOSED";
            case "RETIRE" -> "REPLACED";
            case "EXPIRE" -> "EXPIRED";
            default -> card.status();
        };
        cards.put(card.cardId(), new CardInfo(card.cardId(), next, card.fundingType(), card.productCode(), card.customerRef(),
                card.accountRef(), card.originRequestId(), card.expiresAtMillis(), card.pinState(), card.replacedBy(),
                card.replaces(), card.used(), card.controls(), card.sequence()));
        return next;
    }

    @Override
    public CardInfo getCard(StepCommand c) {
        record("getCard", c.step());
        CardInfo card = cards.get(c.cardId());
        if (card == null) {
            throw ApplicationFailure.newNonRetryableFailure(ErrorTypes.CARD_NOT_FOUND, ErrorTypes.CARD_NOT_FOUND);
        }
        return card;
    }

    @Override
    public ExpiringPage findExpiringCards(StepCommand c) {
        record("findExpiringCards", c.step());
        List<CardInfo> expiring = cards.values().stream()
                .filter(card -> card.expiresAtMillis() != null && "ACTIVE".equals(card.status()))
                .sorted((a, b) -> a.cardId().compareTo(b.cardId()))
                .toList();
        return new ExpiringPage(expiring, null);
    }

    @Override public String bureau(StepCommand c) { record("bureau", c.step() + "/" + c.param("op")); return "RECONCILE".equals(c.param("op")) ? "ordered=1" : "batch-1"; }
    @Override public void preparePrintData(StepCommand c) { record("preparePrintData", c.step()); }
    @Override public String courier(StepCommand c) { record("courier", c.step() + "/" + c.param("op")); return "trk-1"; }
    @Override public void sendOtp(StepCommand c) { record("sendOtp", c.step()); }
    @Override public void resetOtp(StepCommand c) { record("resetOtp", c.step()); }
    @Override public void notifyCustomer(StepCommand c) { record("notifyCustomer", c.step()); }
}
