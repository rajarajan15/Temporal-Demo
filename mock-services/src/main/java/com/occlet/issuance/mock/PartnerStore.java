package com.occlet.issuance.mock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * State for the mock core banking system, card bureau, courier and OTP service. Bureau and courier
 * orders are tracked per request, so the demo panel can offer exactly the partner events that are
 * possible next, and so events can be sent in a valid order.
 */
@Component
public class PartnerStore {
    private final String otpCode;
    private final int otpAttempts;

    // Core banking
    private final Map<String, String> openApplications = new HashMap<>();
    private final Map<String, String> slotByRegistration = new HashMap<>();
    private final Map<String, String> cardAccounts = new HashMap<>();
    private final Map<String, Long> fees = new HashMap<>();
    private final Set<String> reversedFees = new HashSet<>();
    // Bureau and courier, per tenant:request
    private final Map<String, Track> tracks = new LinkedHashMap<>();
    // OTP, per tenant:request
    private final Map<String, Otp> otps = new HashMap<>();
    // Production totals per tenant, for stock control and reconciliation
    private final Map<String, int[]> production = new HashMap<>();

    public PartnerStore(@Value("${mock.otp.code:246810}") String otpCode, @Value("${mock.otp.attempts:3}") int otpAttempts) {
        this.otpCode = otpCode;
        this.otpAttempts = otpAttempts;
    }

    /** One request's bureau order and courier shipment. */
    public static final class Track {
        final String tenant;
        final String requestId;
        String cardId;
        String bureauRef;
        String bureauState;
        String courierRef;
        String courierState;
        String trackingRef;
        String batchRef;
        int ordered;
        int produced;
        int failed;
        int dispatches;

        Track(String tenant, String requestId) {
            this.tenant = tenant;
            this.requestId = requestId;
        }
    }

    public record TrackView(String requestId, String cardId, String bureauRef, String bureauState, String courierRef,
            String courierState, String trackingRef, String batchRef, int ordered, int produced, int failed, int dispatches) {}

    public record NextEvent(String type, String source, String ref, String cardId) {}

    public record OtpResult(boolean verified, int attemptsLeft, boolean locked) {}

    private static final class Otp {
        int attemptsLeft;
        boolean locked;
        boolean sent;
    }

    // ---------- core banking ----------

    public synchronized void registerApplication(String key, String customerRef, String accountRef, String productCode) {
        String tenant = MockGate.tenantOf(key);
        String slot = tenant + "|" + customerRef + "|" + accountRef + "|" + productCode;
        String holder = openApplications.get(slot);
        if (holder != null && !holder.equals(key)) {
            throw new MockException(HttpStatus.UNPROCESSABLE_ENTITY, "DUPLICATE_REQUEST");
        }
        openApplications.put(slot, key);
        slotByRegistration.put(key, slot);
    }

    public synchronized void releaseApplication(String registrationKey) {
        String slot = slotByRegistration.remove(registrationKey);
        if (slot != null && registrationKey.equals(openApplications.get(slot))) {
            openApplications.remove(slot);
        }
    }

    /** Debit needs an active savings or current account. References containing these words steer the mock. */
    public void checkAccount(String accountRef, String fundingType) {
        String ref = accountRef.toLowerCase();
        if ("DEBIT".equals(fundingType) && (ref.contains("frozen") || ref.contains("dormant") || ref.contains("closed"))) {
            throw new MockException(HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_INELIGIBLE");
        }
    }

    public synchronized String setUpCardAccount(String key, String fundingType) {
        String accountId = ("CREDIT".equals(fundingType) ? "cca_" : "lnk_") + Integer.toHexString(key.hashCode() & 0xfffffff);
        cardAccounts.put(key, accountId);
        return accountId;
    }

    public synchronized void closeCardAccount(String setupKey) {
        cardAccounts.remove(setupKey);
    }

    public synchronized long chargeFee(String key, long amountMinor) {
        fees.put(key, amountMinor);
        return amountMinor;
    }

    public synchronized void reverseFee(String chargeKey) {
        if (fees.containsKey(chargeKey)) {
            reversedFees.add(chargeKey);
        }
    }

    // ---------- bureau ----------

    public synchronized String bureau(String key, String op, String cardId, Map<String, String> params) {
        Track track = track(key);
        track.cardId = cardId;
        String step = key.split(":", 3)[2];
        return switch (op) {
            case "ADD_TO_BATCH" -> {
                track.batchRef = "batch_" + Long.toString(System.currentTimeMillis() / 60_000, 36);
                yield track.batchRef;
            }
            case "SUBMIT" -> {
                track.bureauRef = step;
                track.bureauState = "SUBMITTED";
                track.ordered++;
                totals(track.tenant)[0]++;
                yield step;
            }
            case "PACK" -> "PACKED";
            case "RECONCILE" -> {
                if (track.ordered != track.produced + track.failed) {
                    throw new MockException(HttpStatus.UNPROCESSABLE_ENTITY, "BATCH_COUNTS_MISMATCH");
                }
                yield "ordered=" + track.ordered + ";produced=" + track.produced + ";failed=" + track.failed;
            }
            default -> throw new MockException(HttpStatus.UNPROCESSABLE_ENTITY, "UNKNOWN_OPERATION");
        };
    }

    // ---------- courier ----------

    public synchronized String courier(String key, String op, String cardId) {
        Track track = track(key);
        track.cardId = cardId;
        String step = key.split(":", 3)[2];
        switch (op) {
            case "DISPATCH", "REDISPATCH" -> {
                track.courierRef = step;
                track.courierState = "ORDERED";
                track.dispatches++;
                if (track.trackingRef == null) {
                    track.trackingRef = "trk_" + Integer.toHexString(key.hashCode() & 0xfffffff);
                }
            }
            case "DESTROY" -> track.courierState = "DESTROYED";
            default -> throw new MockException(HttpStatus.UNPROCESSABLE_ENTITY, "UNKNOWN_OPERATION");
        }
        return track.trackingRef;
    }

    // ---------- partner events ----------

    /** The bureau and courier events that can happen next for this request, in a valid order. */
    public synchronized List<NextEvent> next(String tenant, String requestId) {
        List<NextEvent> next = new ArrayList<>();
        Track track = tracks.get(tenant + ":" + requestId);
        if (track == null) {
            return next;
        }
        if ("SUBMITTED".equals(track.bureauState)) {
            next.add(new NextEvent("BUREAU_ACCEPTED", "BUREAU", track.bureauRef, track.cardId));
            next.add(new NextEvent("BUREAU_REJECTED", "BUREAU", track.bureauRef, track.cardId));
        } else if ("ACCEPTED".equals(track.bureauState)) {
            next.add(new NextEvent("CARD_PRODUCED", "BUREAU", track.bureauRef, track.cardId));
            next.add(new NextEvent("QC_FAILED", "BUREAU", track.bureauRef, track.cardId));
        }
        if ("ORDERED".equals(track.courierState)) {
            next.add(new NextEvent("DISPATCHED", "COURIER", track.courierRef, track.cardId));
        } else if ("DISPATCHED".equals(track.courierState)) {
            next.add(new NextEvent("DELIVERED", "COURIER", track.courierRef, track.cardId));
            next.add(new NextEvent("DELIVERY_FAILED", "COURIER", track.courierRef, track.cardId));
            next.add(new NextEvent("RETURNED", "COURIER", track.courierRef, track.cardId));
        } else if ("FAILED".equals(track.courierState)) {
            next.add(new NextEvent("RETURNED", "COURIER", track.courierRef, track.cardId));
        }
        return next;
    }

    /** Records that an event happened. Refuses an event that is not possible now. */
    public synchronized NextEvent happen(String tenant, String requestId, String type) {
        NextEvent event = next(tenant, requestId).stream().filter(e -> e.type().equals(type)).findFirst()
                .orElseThrow(() -> new MockException(HttpStatus.CONFLICT, "EVENT_NOT_POSSIBLE_NOW"));
        Track track = tracks.get(tenant + ":" + requestId);
        int[] totals = totals(tenant);
        switch (type) {
            case "BUREAU_ACCEPTED" -> track.bureauState = "ACCEPTED";
            case "BUREAU_REJECTED" -> track.bureauState = "REJECTED";
            case "CARD_PRODUCED" -> {
                track.bureauState = "PRODUCED";
                track.produced++;
                totals[1]++;
            }
            case "QC_FAILED" -> {
                track.bureauState = "QC_FAILED";
                track.failed++;
                totals[2]++;
            }
            case "DISPATCHED" -> track.courierState = "DISPATCHED";
            case "DELIVERED" -> track.courierState = "DELIVERED";
            case "DELIVERY_FAILED" -> track.courierState = "FAILED";
            case "RETURNED" -> track.courierState = "RETURNED";
            default -> { }
        }
        // A rejected order was never made, so it does not count as ordered either.
        if ("BUREAU_REJECTED".equals(type)) {
            track.ordered--;
            totals[0]--;
        }
        return event;
    }

    public synchronized List<TrackView> tracks(String tenant) {
        List<TrackView> views = new ArrayList<>();
        tracks.values().stream().filter(t -> t.tenant.equals(tenant)).forEach(t -> views.add(new TrackView(t.requestId,
                t.cardId, t.bureauRef, t.bureauState, t.courierRef, t.courierState, t.trackingRef, t.batchRef, t.ordered,
                t.produced, t.failed, t.dispatches)));
        return views;
    }

    /** Ordered, produced and spoiled cards for a tenant: every blank is accounted for (spec step 33). */
    public synchronized Map<String, Integer> production(String tenant) {
        int[] totals = totals(tenant);
        return Map.of("ordered", totals[0], "produced", totals[1], "spoiled", totals[2]);
    }

    // ---------- OTP ----------

    public synchronized void sendOtp(String key) {
        String[] parts = key.split(":", 3);
        Otp otp = otps.computeIfAbsent(parts[0] + ":" + parts[1], k -> new Otp());
        otp.sent = true;
        if (!otp.locked) {
            otp.attemptsLeft = otpAttempts;
        }
    }

    public synchronized void resetOtp(String key) {
        String[] parts = key.split(":", 3);
        Otp otp = otps.computeIfAbsent(parts[0] + ":" + parts[1], k -> new Otp());
        otp.locked = false;
        otp.attemptsLeft = otpAttempts;
    }

    /** Called by the API, never by a workflow. The code is not logged. */
    public synchronized OtpResult verifyOtp(String tenant, String requestId, String code) {
        Otp otp = otps.get(tenant + ":" + requestId);
        if (otp == null || !otp.sent) {
            throw new MockException(HttpStatus.CONFLICT, "NO_OTP_SENT");
        }
        if (otp.locked) {
            return new OtpResult(false, 0, true);
        }
        if (otpCode.equals(code)) {
            otp.sent = false;
            return new OtpResult(true, otp.attemptsLeft, false);
        }
        otp.attemptsLeft = Math.max(0, otp.attemptsLeft - 1);
        otp.locked = otp.attemptsLeft == 0;
        return new OtpResult(false, otp.attemptsLeft, otp.locked);
    }

    public String demoOtpCode() {
        return otpCode;
    }

    public synchronized void reset() {
        openApplications.clear();
        slotByRegistration.clear();
        cardAccounts.clear();
        fees.clear();
        reversedFees.clear();
        tracks.clear();
        otps.clear();
        production.clear();
    }

    private Track track(String key) {
        String[] parts = key.split(":", 3);
        if (parts.length < 3) {
            throw new MockException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY");
        }
        return tracks.computeIfAbsent(parts[0] + ":" + parts[1], k -> new Track(parts[0], parts[1]));
    }

    private int[] totals(String tenant) {
        return production.computeIfAbsent(tenant, t -> new int[3]);
    }
}
