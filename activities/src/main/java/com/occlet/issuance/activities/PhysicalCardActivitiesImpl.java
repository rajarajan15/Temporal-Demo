package com.occlet.issuance.activities;

import com.occlet.issuance.activities.api.PhysicalCardActivities;
import com.occlet.issuance.activities.api.RequestScope;
import com.occlet.issuance.activities.api.StepCommand;
import com.occlet.issuance.contracts.CardInfo;
import com.occlet.issuance.contracts.CardRef;
import com.occlet.issuance.contracts.CardType;
import com.occlet.issuance.contracts.CheckResult;
import com.occlet.issuance.contracts.ErrorTypes;
import com.occlet.issuance.contracts.ExpiringPage;
import com.occlet.issuance.contracts.FundingType;
import com.occlet.issuance.contracts.PhysicalCardRequest;
import com.occlet.issuance.ports.BureauPort;
import com.occlet.issuance.ports.CardLifecyclePort;
import com.occlet.issuance.ports.CoreBankingPort;
import com.occlet.issuance.ports.CourierPort;
import com.occlet.issuance.ports.CreditPort;
import com.occlet.issuance.ports.KycPort;
import com.occlet.issuance.ports.NotificationPort;
import com.occlet.issuance.ports.OtpPort;
import com.occlet.issuance.ports.ScreeningPort;
import io.temporal.activity.Activity;
import io.temporal.activity.ActivityExecutionContext;
import io.temporal.failure.ApplicationFailure;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Thin translation layer for physical journeys: build the key, call one port, map its failure. */
public class PhysicalCardActivitiesImpl implements PhysicalCardActivities {
    // Moves to per-tenant product configuration in milestone 6.
    static final Set<String> DEBIT_PRODUCTS = Set.of("PHYSICAL_DEBIT_STANDARD", "PHYSICAL_DEBIT_PREMIUM");
    static final Set<String> CREDIT_PRODUCTS = Set.of("PHYSICAL_CREDIT_STANDARD", "PHYSICAL_CREDIT_PREMIUM");
    static final long MAX_CREDIT_LIMIT_MINOR = 5_000_000L;
    static final int PRINT_DATA_CHUNKS = 5;

    private final KycPort kyc;
    private final CoreBankingPort coreBanking;
    private final ScreeningPort screening;
    private final CreditPort credit;
    private final CardLifecyclePort cards;
    private final BureauPort bureau;
    private final CourierPort courier;
    private final OtpPort otp;
    private final NotificationPort notifications;
    private final long printChunkPauseMillis;

    public PhysicalCardActivitiesImpl(KycPort kyc, CoreBankingPort coreBanking, ScreeningPort screening, CreditPort credit,
            CardLifecyclePort cards, BureauPort bureau, CourierPort courier, OtpPort otp, NotificationPort notifications,
            long printChunkPauseMillis) {
        this.kyc = kyc;
        this.coreBanking = coreBanking;
        this.screening = screening;
        this.credit = credit;
        this.cards = cards;
        this.bureau = bureau;
        this.courier = courier;
        this.otp = otp;
        this.notifications = notifications;
        this.printChunkPauseMillis = printChunkPauseMillis;
    }

    @Override
    public List<String> checkCompleteness(PhysicalCardRequest request) {
        if (request.cardType() != CardType.PHYSICAL || request.fundingType() == null) {
            throw business(ErrorTypes.UNSUPPORTED_CARD_TYPE);
        }
        boolean creditCard = request.fundingType() == FundingType.CREDIT;
        if (!(creditCard ? CREDIT_PRODUCTS : DEBIT_PRODUCTS).contains(request.productCode())) {
            throw business(ErrorTypes.INVALID_PRODUCT);
        }
        List<String> missing = new ArrayList<>();
        if (blank(request.nameRef())) {
            missing.add("NAME_ON_CARD");
        }
        if (blank(request.addressRef())) {
            missing.add("DELIVERY_ADDRESS");
        }
        if (blank(request.consentVersion()) || request.consentAtMillis() == null) {
            missing.add("CONSENT");
        }
        if (blank(request.disclosureVersion())) {
            missing.add("DISCLOSURE");
        }
        if (creditCard) {
            if (blank(request.incomeBand())) {
                missing.add("INCOME_BAND");
            }
            if (request.requestedLimitMinor() == null || request.requestedLimitMinor() <= 0) {
                missing.add("REQUESTED_LIMIT");
            } else if (request.requestedLimitMinor() > MAX_CREDIT_LIMIT_MINOR) {
                throw business(ErrorTypes.LIMIT_EXCEEDS_POLICY);
            }
            if (request.documentRefs() == null || request.documentRefs().isEmpty()) {
                missing.add("INCOME_DECLARATION");
            }
        }
        return missing;
    }

    @Override
    public void registerApplication(StepCommand command) {
        FailureMapper.run(() -> coreBanking.registerApplication(key(command), command.param("customerRef"),
                command.param("accountRef"), command.param("productCode")));
    }

    @Override
    public void releaseApplication(StepCommand command) {
        FailureMapper.run(() -> coreBanking.releaseApplication(key(command), keyFor(command, "registrationStep")));
    }

    @Override
    public void checkAccount(StepCommand command) {
        FailureMapper.run(() -> coreBanking.checkAccount(key(command), command.param("accountRef"), command.param("fundingType")));
    }

    @Override
    public CheckResult runCheck(StepCommand command) {
        String key = key(command);
        String customer = command.param("customerRef");
        return FailureMapper.call(() -> switch (String.valueOf(command.param("check"))) {
            case "KYC" -> new CheckResult(kyc.check(key, customer).name(), null);
            case "SANCTIONS" -> screening.sanctions(key, customer);
            case "FRAUD" -> screening.fraud(key, customer, command.param("accountRef"));
            case "CREDIT" -> credit.assess(key, customer, command.param("incomeBand"), parseLong(command.param("requestedLimitMinor")));
            case "ELIGIBILITY" -> coreBanking.eligibility(key, customer, command.param("accountRef"));
            case "ADDRESS" -> coreBanking.verifyAddress(key, command.param("addressRef"));
            default -> throw new IllegalArgumentException("Unknown check");
        });
    }

    @Override
    public String setUpAccount(StepCommand command) {
        return FailureMapper.call(() -> coreBanking.setUpCardAccount(key(command), command.param("customerRef"),
                command.param("accountRef"), command.param("fundingType"), parseLong(command.param("limitMinor"))));
    }

    @Override
    public void closeAccount(StepCommand command) {
        FailureMapper.run(() -> coreBanking.closeCardAccount(key(command), keyFor(command, "setupStep")));
    }

    @Override
    public long chargeFee(StepCommand command) {
        long amount = Boolean.parseBoolean(command.param("waive")) ? 0 : parseLong(command.param("amountMinor"));
        return FailureMapper.call(() -> coreBanking.chargeFee(key(command), command.param("accountRef"), amount));
    }

    @Override
    public void reverseFee(StepCommand command) {
        FailureMapper.run(() -> coreBanking.reverseFee(key(command), keyFor(command, "chargeStep")));
    }

    @Override
    public void settleFee(StepCommand command) {
        FailureMapper.run(() -> coreBanking.settleFee(key(command), keyFor(command, "chargeStep")));
    }

    @Override
    public CardRef createPhysicalCard(StepCommand command) {
        Map<String, String> attributes = new LinkedHashMap<>(command.params());
        return FailureMapper.call(() -> cards.create(key(command), attributes));
    }

    @Override
    public void releaseCard(StepCommand command) {
        FailureMapper.run(() -> cards.release(key(command), keyFor(command, "creationStep")));
    }

    @Override
    public String cardOperation(StepCommand command) {
        Map<String, String> params = new LinkedHashMap<>(command.params());
        String op = params.remove("op");
        return FailureMapper.call(() -> cards.operate(key(command), command.cardId(), op, params));
    }

    @Override
    public CardInfo getCard(StepCommand command) {
        return FailureMapper.call(() -> cards.get(command.scope().tenantId(), command.cardId()));
    }

    @Override
    public ExpiringPage findExpiringCards(StepCommand command) {
        return FailureMapper.call(() -> cards.findExpiring(command.scope().tenantId(), parseLong(command.param("leadSeconds")),
                command.param("after"), (int) parseLong(command.param("pageSize"))));
    }

    @Override
    public String bureau(StepCommand command) {
        Map<String, String> params = new LinkedHashMap<>(command.params());
        String op = params.remove("op");
        return FailureMapper.call(() -> bureau.operation(key(command), op, command.cardId(), params));
    }

    @Override
    public void preparePrintData(StepCommand command) {
        ActivityExecutionContext context = Activity.getExecutionContext();
        int next = context.getHeartbeatDetails(Integer.class).orElse(0);
        String key = key(command);
        for (int chunk = next; chunk < PRINT_DATA_CHUNKS; chunk++) {
            int current = chunk;
            FailureMapper.run(() -> bureau.printDataChunk(key + "-c" + current, command.cardId(), current));
            pause();
            context.heartbeat(chunk + 1);
        }
    }

    @Override
    public String courier(StepCommand command) {
        return FailureMapper.call(() -> courier.operation(key(command), command.param("op"), command.cardId(),
                command.param("deliveryMethod"), command.param("addressRef")));
    }

    @Override
    public void sendOtp(StepCommand command) {
        FailureMapper.run(() -> otp.send(key(command)));
    }

    @Override
    public void resetOtp(StepCommand command) {
        FailureMapper.run(() -> otp.reset(key(command)));
    }

    @Override
    public void notifyCustomer(StepCommand command) {
        FailureMapper.run(() -> notifications.send(key(command), command.param("template"), command.param("customerRef")));
    }

    private void pause() {
        if (printChunkPauseMillis <= 0) {
            return;
        }
        try {
            Thread.sleep(printChunkPauseMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String key(StepCommand command) {
        return IdempotencyKeys.of(command.scope(), command.step());
    }

    /** The key another step used, for undoing it by its own key. */
    private static String keyFor(StepCommand command, String param) {
        return IdempotencyKeys.of(new RequestScope(command.scope().tenantId(), command.scope().requestId()), command.param(param));
    }

    private static long parseLong(String value) {
        try {
            return value == null ? 0 : Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static ApplicationFailure business(String code) {
        return ApplicationFailure.newNonRetryableFailure(code, code);
    }
}
