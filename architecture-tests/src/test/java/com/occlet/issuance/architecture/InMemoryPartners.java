package com.occlet.issuance.architecture;

import com.occlet.issuance.contracts.CardInfo;
import com.occlet.issuance.contracts.CardRef;
import com.occlet.issuance.contracts.CheckResult;
import com.occlet.issuance.contracts.ExpiringPage;
import com.occlet.issuance.contracts.KycDecision;
import com.occlet.issuance.ports.BureauPort;
import com.occlet.issuance.ports.CardLifecyclePort;
import com.occlet.issuance.ports.CoreBankingPort;
import com.occlet.issuance.ports.CourierPort;
import com.occlet.issuance.ports.CreditPort;
import com.occlet.issuance.ports.KycPort;
import com.occlet.issuance.ports.NotificationPort;
import com.occlet.issuance.ports.OtpPort;
import com.occlet.issuance.ports.ScreeningPort;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Every physical partner behind its real port, in memory. Each card holds a Luhn-valid fake card
 * number that never leaves this class, so a leak into history would be caught by the scanner.
 */
final class InMemoryPartners implements KycPort, CoreBankingPort, ScreeningPort, CreditPort, BureauPort, CourierPort, OtpPort,
        CardLifecyclePort, NotificationPort {
    private final Map<String, CardInfo> cards = new ConcurrentHashMap<>();
    private final Map<String, String> fakePans = new ConcurrentHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger();

    void addCard(String cardId, String funding, Long expiresAt) {
        cards.put(cardId, new CardInfo(cardId, "ACTIVE", funding, "PHYSICAL_" + funding + "_STANDARD", "customer-1", "account-1",
                "origin-1", expiresAt, "SET", null, null, true, "DOMESTIC_ATM", 1));
        fakePans.put(cardId, "4111111111111111");
    }

    @Override public KycDecision check(String key, String customerRef) { return KycDecision.APPROVED; }
    @Override public void registerApplication(String key, String customerRef, String accountRef, String productCode) { }
    @Override public void releaseApplication(String key, String registrationKey) { }
    @Override public void checkAccount(String key, String accountRef, String fundingType) { }
    @Override public CheckResult eligibility(String key, String customerRef, String accountRef) { return new CheckResult("ELIGIBLE", null); }
    @Override public CheckResult verifyAddress(String key, String addressRef) { return new CheckResult("VERIFIED", null); }
    @Override public String setUpCardAccount(String key, String c, String a, String f, long limit) { return "acct-1"; }
    @Override public void closeCardAccount(String key, String setupKey) { }
    @Override public long chargeFee(String key, String accountRef, long amountMinor) { return amountMinor; }
    @Override public void reverseFee(String key, String chargeKey) { }
    @Override public void settleFee(String key, String chargeKey) { }
    @Override public CheckResult sanctions(String key, String customerRef) { return new CheckResult("CLEAR", null); }
    @Override public CheckResult fraud(String key, String customerRef, String accountRef) { return new CheckResult("LOW", null); }
    @Override public CheckResult assess(String key, String c, String band, long limit) { return new CheckResult("APPROVE", limit); }
    @Override public String operation(String key, String op, String cardId, Map<String, String> params) { return "ok-" + op.toLowerCase(); }
    @Override public void printDataChunk(String key, String cardId, int chunk) { }
    @Override public String operation(String key, String op, String cardId, String method, String addressRef) { return "trk-1"; }
    @Override public void send(String key) { }
    @Override public void reset(String key) { }
    @Override public void send(String key, String template, String customerRef) { }

    @Override
    public CardRef create(String key, Map<String, String> attributes) {
        String id = "card_MEM" + (char) ('A' + sequence.getAndIncrement());
        String old = attributes.get("oldCardId");
        cards.put(id, new CardInfo(id, "CREATED", attributes.getOrDefault("fundingType", "DEBIT"), attributes.get("productCode"),
                attributes.getOrDefault("customerRef", "customer-1"), attributes.getOrDefault("accountRef", "account-1"),
                key.split(":", 3)[1], null, "PENDING", null, old, false, null, 1));
        fakePans.put(id, "4111111111111111");
        return new CardRef(id, "tok_" + id);
    }

    @Override public void release(String key, String creationKey) { }

    @Override
    public String operate(String key, String cardId, String op, Map<String, String> params) {
        CardInfo card = cards.get(cardId);
        String next = switch (op) {
            case "STATUS" -> params.get("status");
            case "ACTIVATE", "UNLOCK" -> "ACTIVE";
            case "LOCK" -> "TEMP_LOCKED";
            case "HOTLIST" -> "BLOCKED";
            case "CLOSE" -> "CLOSED";
            case "RETIRE" -> "REPLACED";
            case "EXPIRE" -> "EXPIRED";
            default -> card.status();
        };
        cards.put(cardId, new CardInfo(cardId, next, card.fundingType(), card.productCode(), card.customerRef(), card.accountRef(),
                card.originRequestId(), card.expiresAtMillis(), card.pinState(), card.replacedBy(), card.replaces(), card.used(),
                card.controls(), card.sequence()));
        return next;
    }

    @Override public CardInfo get(String tenantId, String cardId) { return cards.get(cardId); }

    @Override
    public ExpiringPage findExpiring(String tenantId, long leadSeconds, String after, int pageSize) {
        return new ExpiringPage(cards.values().stream().filter(c -> c.expiresAtMillis() != null && "ACTIVE".equals(c.status()))
                .sorted((a, b) -> a.cardId().compareTo(b.cardId())).toList(), null);
    }

    List<String> pans() {
        return List.copyOf(fakePans.values());
    }
}
