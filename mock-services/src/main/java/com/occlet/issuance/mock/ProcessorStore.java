package com.occlet.issuance.mock;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Mock processor records. The fake PAN stays inside this class and is never returned.
 *
 * <p>For physical cards the processor is, for now, the owner of current card state (amendment A17).
 * It refuses invalid transitions with INVALID_CARD_STATE, for example unlocking a hotlisted card or
 * replacing a card twice. Virtual cards keep their original, unchecked behaviour.
 */
@Component
public class ProcessorStore {
    private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    static final long VALIDITY_MILLIS = 3L * 365 * 24 * 3600 * 1000;
    static final String DEFAULT_CONTROLS = "DOMESTIC_ATM,DOMESTIC_POS";
    static final Set<String> CONTROL_CODES = Set.of("DOMESTIC_ATM", "DOMESTIC_POS", "ONLINE", "INTERNATIONAL", "CONTACTLESS");

    /** Allowed physical card moves (physical card specification, card status table). */
    private static final Map<String, Set<String>> MOVES = Map.ofEntries(
            Map.entry("CREATED", Set.of("PERSONALIZED", "IN_PRODUCTION", "CLOSED")),
            Map.entry("PERSONALIZED", Set.of("IN_PRODUCTION", "CLOSED")),
            Map.entry("IN_PRODUCTION", Set.of("PRODUCED", "PRODUCTION_FAILED", "CLOSED")),
            Map.entry("PRODUCTION_FAILED", Set.of("IN_PRODUCTION", "CLOSED")),
            Map.entry("PRODUCED", Set.of("SHIPPED", "CLOSED")),
            Map.entry("SHIPPED", Set.of("SHIPPED", "DELIVERED", "RETURNED", "BLOCKED", "CLOSED")),
            Map.entry("RETURNED", Set.of("SHIPPED", "CLOSED")),
            Map.entry("DELIVERED", Set.of("ACTIVE", "BLOCKED", "CLOSED")),
            Map.entry("ACTIVE", Set.of("TEMP_LOCKED", "BLOCKED", "REPLACED", "EXPIRED", "CLOSED")),
            Map.entry("TEMP_LOCKED", Set.of("ACTIVE", "BLOCKED", "EXPIRED", "CLOSED")),
            Map.entry("BLOCKED", Set.of("CLOSED")),
            Map.entry("REPLACED", Set.of("CLOSED")),
            Map.entry("EXPIRED", Set.of("CLOSED")),
            Map.entry("CLOSED", Set.of()));

    private final SecureRandom random = new SecureRandom();
    // Sorted by card ID, so reconciliation can page through in a stable order.
    private final Map<String, Card> cards = new TreeMap<>();
    private final Map<String, String> cardIdByCreationKey = new HashMap<>();
    private final Set<String> cancelledCreationKeys = new HashSet<>();

    public record Created(String cardId, String token) {}

    public record CardView(String cardId, String status, long limitMinor, String productCode, String replacedBy,
            String fundingType, String customerRef, String originRequestId, String replaces, Long expiresAtMillis, String pinState) {}

    /** What the platform may read about a physical card. No card number. */
    public record PhysicalView(String cardId, String status, String fundingType, String productCode, String customerRef,
            String accountRef, String originRequestId, Long expiresAtMillis, String pinState, String replacedBy,
            String replaces, boolean used, String controls, int sequence) {}

    public record CardSummary(String cardId, String status) {}

    public record Page(List<CardSummary> cards, String nextCursor) {}

    public record ExpiringPage(List<PhysicalView> cards, String nextCursor) {}

    public record Authorisation(boolean approved, String reason, String originRequestId) {}

    private static final class Card {
        final String cardId;
        final String tenant;
        final String productCode;
        @SuppressWarnings("unused")
        final String fakePan;
        String status = "INACTIVE";
        long limitMinor;
        String replacedBy;
        boolean physical;
        String fundingType;
        String customerRef;
        String accountRef;
        String originRequestId;
        Long expiresAtMillis;
        String pinState = "NONE";
        String replaces;
        boolean used;
        String controls;
        int sequence = 1;

        Card(String cardId, String tenant, String productCode, String fakePan) {
            this.cardId = cardId;
            this.tenant = tenant;
            this.productCode = productCode;
            this.fakePan = fakePan;
        }
    }

    public synchronized Created create(String creationKey, String productCode) {
        if (cancelledCreationKeys.contains(creationKey)) {
            throw new MockException(HttpStatus.CONFLICT, "CARD_CREATION_CANCELLED");
        }
        Created created = newCard(MockGate.tenantOf(creationKey), productCode, null);
        cardIdByCreationKey.put(creationKey, created.cardId());
        return created;
    }

    /** A card the platform never issued, for demonstrating reconciliation. */
    public synchronized Created createOrphan(String tenant) {
        Created created = newCard(tenant, "PHYSICAL_DEBIT_STANDARD", null);
        cards.get(created.cardId()).status = "ACTIVE";
        return created;
    }

    /** Tolerates a creation that never happened, and blocks one that arrives late. */
    public synchronized void cancelByCreationKey(String tenant, String creationKey) {
        if (!tenant.equals(MockGate.tenantOf(creationKey))) {
            throw new MockException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND");
        }
        cancelledCreationKeys.add(creationKey);
        String cardId = cardIdByCreationKey.get(creationKey);
        if (cardId != null) {
            cards.get(cardId).status = "CANCELLED";
        }
    }

    public synchronized void setLimit(String tenant, String cardId, long limitMinor) {
        card(tenant, cardId).limitMinor = limitMinor;
    }

    public synchronized void setStatus(String tenant, String cardId, String status) {
        card(tenant, cardId).status = status;
    }

    public synchronized void linkReplacement(String tenant, String oldCardId, String newCardId) {
        card(tenant, newCardId);
        card(tenant, oldCardId).replacedBy = newCardId;
    }

    // ---------- physical cards ----------

    /**
     * Steps 20, P7, I8 and N7. With an old card, the new one replaces it: refused when the old card is
     * already being replaced (fixes the double-reissue limitation) or has ended.
     */
    public synchronized Created createPhysical(String creationKey, Map<String, String> attributes) {
        if (cancelledCreationKeys.contains(creationKey)) {
            throw new MockException(HttpStatus.CONFLICT, "CARD_CREATION_CANCELLED");
        }
        String tenant = MockGate.tenantOf(creationKey);
        String[] parts = creationKey.split(":", 3);
        String oldCardId = attributes.get("oldCardId");
        Card old = null;
        if (oldCardId != null) {
            old = card(tenant, oldCardId);
            // A blocked or closed card can still be reissued; one already replaced cannot be replaced again.
            if (old.replacedBy != null || "REPLACED".equals(old.status)) {
                throw new MockException(HttpStatus.CONFLICT, "INVALID_CARD_STATE");
            }
        }
        boolean keepNumber = old != null && Boolean.parseBoolean(attributes.get("keepNumber"));
        Created created = newCard(tenant, attributes.getOrDefault("productCode", old == null ? null : old.productCode),
                keepNumber ? old.fakePan : null);
        Card card = cards.get(created.cardId());
        card.physical = true;
        card.status = "CREATED";
        card.fundingType = attributes.getOrDefault("fundingType", old == null ? null : old.fundingType);
        card.customerRef = attributes.getOrDefault("customerRef", old == null ? null : old.customerRef);
        card.accountRef = attributes.getOrDefault("accountRef", old == null ? null : old.accountRef);
        card.originRequestId = parts.length > 1 ? parts[1] : null;
        card.expiresAtMillis = System.currentTimeMillis() + VALIDITY_MILLIS;
        if (old != null) {
            card.replaces = old.cardId;
            card.sequence = keepNumber ? old.sequence + 1 : 1;
            card.limitMinor = old.limitMinor;
            old.replacedBy = card.cardId;
        }
        cardIdByCreationKey.put(creationKey, created.cardId());
        return created;
    }

    /** Undo of a physical creation: the card is closed and its old card is free to be replaced again. */
    public synchronized void releasePhysical(String tenant, String creationKey) {
        if (!tenant.equals(MockGate.tenantOf(creationKey))) {
            throw new MockException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND");
        }
        cancelledCreationKeys.add(creationKey);
        String cardId = cardIdByCreationKey.get(creationKey);
        if (cardId == null) {
            return;
        }
        Card card = cards.get(cardId);
        card.status = "CLOSED";
        if (card.replaces != null) {
            Card old = cards.get(card.replaces);
            if (old != null && cardId.equals(old.replacedBy)) {
                old.replacedBy = null;
            }
        }
    }

    /** A lifecycle operation. Returns the status afterwards. Repeating a completed move changes nothing. */
    public synchronized String operate(String tenant, String cardId, String op, Map<String, String> params) {
        Card card = physical(tenant, cardId);
        switch (op) {
            case "STATUS" -> move(card, params.get("status"));
            // Telling switch, network and wallets the status must also work for a card that has just been closed.
            case "NETWORK_SYNC" -> { }
            case "ATTRIBUTES", "SECURITY_VALUES", "LINKED_SERVICES", "INTERIM", "SETTLE" -> requireOpen(card);
            case "CREATE_RECORD" -> require(card, "CREATED");
            case "DEFAULT_CONTROLS" -> {
                requireOpen(card);
                card.controls = DEFAULT_CONTROLS;
            }
            case "SAVE_CONTROLS" -> {
                requireOpen(card);
                card.controls = controls(params.get("controls"));
            }
            case "CARRY_OVER" -> {
                Card old = card(tenant, params.get("oldCardId"));
                card.limitMinor = old.limitMinor;
                card.controls = old.controls == null ? DEFAULT_CONTROLS : old.controls;
            }
            case "GREEN_PIN_PENDING" -> {
                Card old = params.get("carryPinFrom") == null ? null : card(tenant, params.get("carryPinFrom"));
                card.pinState = old != null && "SET".equals(old.pinState) ? "SET" : "PENDING";
            }
            case "PIN_SET", "PIN_RESET" -> {
                if (Set.of("CLOSED", "BLOCKED", "REPLACED", "EXPIRED").contains(card.status)) {
                    throw invalid();
                }
                card.pinState = "SET";
            }
            case "ACTIVATE" -> {
                if (!"ACTIVE".equals(card.status)) {
                    require(card, "DELIVERED");
                    card.status = "ACTIVE";
                }
            }
            case "LOCK" -> {
                if (!"TEMP_LOCKED".equals(card.status)) {
                    require(card, "ACTIVE");
                    card.status = "TEMP_LOCKED";
                }
            }
            case "UNLOCK" -> {
                // A permanently blocked card is never unblocked, even if it is found.
                if (!"ACTIVE".equals(card.status)) {
                    require(card, "TEMP_LOCKED");
                    card.status = "ACTIVE";
                }
            }
            case "HOTLIST" -> {
                if (!"BLOCKED".equals(card.status) && !"CLOSED".equals(card.status)) {
                    if (Set.of("REPLACED", "EXPIRED").contains(card.status)) {
                        card.status = "CLOSED";
                    } else {
                        card.status = "BLOCKED";
                    }
                }
            }
            case "CLOSE" -> card.status = "CLOSED";
            case "RETIRE" -> {
                if (!"REPLACED".equals(card.status)) {
                    move(card, "REPLACED");
                }
            }
            case "EXPIRE" -> {
                if (!"EXPIRED".equals(card.status)) {
                    move(card, "EXPIRED");
                }
            }
            default -> throw new MockException(HttpStatus.UNPROCESSABLE_ENTITY, "UNKNOWN_OPERATION");
        }
        return card.status;
    }

    /** Physical cards only: a virtual card answers NOT_A_PHYSICAL_CARD, so callers can tell them apart. */
    public synchronized PhysicalView view(String tenant, String cardId) {
        return view(physical(tenant, cardId));
    }

    public synchronized List<PhysicalView> byCustomer(String tenant, String customerRef) {
        List<PhysicalView> views = new ArrayList<>();
        for (Card card : cards.values()) {
            if (card.physical && card.tenant.equals(tenant) && customerRef.equals(card.customerRef)) {
                views.add(view(card));
            }
        }
        return views;
    }

    /** Usable cards expiring within the lead time that have no replacement yet. */
    public synchronized ExpiringPage expiring(String tenant, long leadSeconds, String after, int pageSize) {
        long horizon = System.currentTimeMillis() + leadSeconds * 1000;
        List<PhysicalView> page = new ArrayList<>();
        String next = null;
        for (Card card : cards.values()) {
            if (!card.physical || !card.tenant.equals(tenant) || (after != null && card.cardId.compareTo(after) <= 0)) {
                continue;
            }
            if (!Set.of("ACTIVE", "TEMP_LOCKED").contains(card.status) || card.replacedBy != null
                    || card.expiresAtMillis == null || card.expiresAtMillis > horizon) {
                continue;
            }
            if (page.size() == pageSize) {
                next = page.get(page.size() - 1).cardId();
                break;
            }
            page.add(view(card));
        }
        return new ExpiringPage(page, next);
    }

    /** Demo: bring a card's expiry close, so the renewal check finds it. */
    public synchronized PhysicalView expireSoon(String tenant, String cardId, long inSeconds) {
        Card card = physical(tenant, cardId);
        card.expiresAtMillis = System.currentTimeMillis() + Math.max(30, inSeconds) * 1000;
        return view(card);
    }

    /** Step 46: approves only if status, security and limits pass (simulated authorisation). */
    public synchronized Authorisation firstUse(String tenant, String cardId) {
        Card card = physical(tenant, cardId);
        String reason = switch (card.status) {
            case "ACTIVE" -> "SET".equals(card.pinState) ? null : "PIN_NOT_SET";
            case "TEMP_LOCKED" -> "CARD_LOCKED";
            case "BLOCKED" -> "CARD_BLOCKED";
            default -> "CARD_NOT_ACTIVE";
        };
        if (reason == null) {
            card.used = true;
        }
        return new Authorisation(reason == null, reason, card.originRequestId);
    }

    public synchronized Page page(String tenant, String after, int pageSize) {
        List<CardSummary> page = new ArrayList<>();
        String nextCursor = null;
        for (Card card : cards.values()) {
            if (!card.tenant.equals(tenant) || (after != null && card.cardId.compareTo(after) <= 0)) {
                continue;
            }
            if (page.size() == pageSize) {
                nextCursor = page.get(page.size() - 1).cardId();
                break;
            }
            page.add(new CardSummary(card.cardId, card.status));
        }
        return new Page(page, nextCursor);
    }

    public synchronized List<CardView> list(String tenant) {
        List<CardView> views = new ArrayList<>();
        cards.values().stream()
                .filter(card -> card.tenant.equals(tenant))
                .forEach(card -> views.add(new CardView(card.cardId, card.status, card.limitMinor, card.productCode,
                        card.replacedBy, card.fundingType, card.customerRef, card.originRequestId, card.replaces,
                        card.expiresAtMillis, card.pinState)));
        return views;
    }

    public synchronized void reset() {
        cards.clear();
        cardIdByCreationKey.clear();
        cancelledCreationKeys.clear();
    }

    private void move(Card card, String target) {
        if (target == null || !MOVES.getOrDefault(card.status, Set.of()).contains(target)) {
            if (card.status.equals(target)) {
                return;
            }
            throw invalid();
        }
        card.status = target;
    }

    private static void require(Card card, String status) {
        if (!status.equals(card.status)) {
            throw invalid();
        }
    }

    private static void requireOpen(Card card) {
        if ("CLOSED".equals(card.status)) {
            throw invalid();
        }
    }

    private static String controls(String requested) {
        if (requested == null || requested.isBlank()) {
            return DEFAULT_CONTROLS;
        }
        List<String> accepted = new ArrayList<>();
        for (String code : requested.split(",")) {
            String trimmed = code.trim();
            if (!CONTROL_CODES.contains(trimmed)) {
                throw new MockException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CONTROLS");
            }
            accepted.add(trimmed);
        }
        return String.join(",", accepted);
    }

    private static MockException invalid() {
        return new MockException(HttpStatus.CONFLICT, "INVALID_CARD_STATE");
    }

    private PhysicalView view(Card card) {
        return new PhysicalView(card.cardId, card.status, card.fundingType, card.productCode, card.customerRef, card.accountRef,
                card.originRequestId, card.expiresAtMillis, card.pinState, card.replacedBy, card.replaces, card.used,
                card.controls, card.sequence);
    }

    private Card physical(String tenant, String cardId) {
        Card card = card(tenant, cardId);
        if (!card.physical) {
            throw new MockException(HttpStatus.UNPROCESSABLE_ENTITY, "NOT_A_PHYSICAL_CARD");
        }
        return card;
    }

    private Created newCard(String tenant, String productCode, String pan) {
        String cardId = "card_" + letters(20);
        String token = "tok_" + letters(24);
        cards.put(cardId, new Card(cardId, tenant, productCode, pan == null ? fakePan() : pan));
        return new Created(cardId, token);
    }

    private Card card(String tenant, String cardId) {
        Card card = cardId == null ? null : cards.get(cardId);
        if (card == null || !card.tenant.equals(tenant)) {
            throw new MockException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND");
        }
        return card;
    }

    private String letters(int length) {
        StringBuilder value = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            value.append(LETTERS.charAt(random.nextInt(LETTERS.length())));
        }
        return value.toString();
    }

    private String fakePan() {
        StringBuilder pan = new StringBuilder("999999");
        for (int i = 0; i < 9; i++) {
            pan.append(random.nextInt(10));
        }
        int sum = 0;
        for (int i = 0; i < pan.length(); i++) {
            int digit = pan.charAt(pan.length() - 1 - i) - '0';
            sum += i % 2 == 0 ? (digit * 2 > 9 ? digit * 2 - 9 : digit * 2) : digit;
        }
        return pan.append((10 - sum % 10) % 10).toString();
    }
}
