package com.occlet.issuance.mock;

import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Sends bureau and courier events. In a demo the presenter presses a button for each one. With
 * automatic events on for a tenant, a clean order runs by itself: accepted then produced, dispatched
 * then delivered.
 */
@Component
public class PartnerEvents {
    private final PartnerStore store;
    private final CallbackSender callbacks;
    private final Map<String, AutoRule> auto = new HashMap<>();

    public record AutoRule(Boolean autoEvents, Long delayMs) {}

    public PartnerEvents(PartnerStore store, CallbackSender callbacks) {
        this.store = store;
        this.callbacks = callbacks;
    }

    public synchronized void setAuto(String tenant, AutoRule rule) {
        auto.put(tenant, rule);
    }

    public synchronized AutoRule auto(String tenant) {
        return auto.getOrDefault(tenant, new AutoRule(false, 1500L));
    }

    public synchronized void reset() {
        auto.clear();
    }

    /** Records the event and sends it to the platform. Refused when not possible now. */
    public String trigger(String tenant, String requestId, String type, String detail) {
        PartnerStore.NextEvent event = store.happen(tenant, requestId, type);
        return callbacks.partnerEvent(tenant, requestId, event.cardId(), event.source(), type, event.ref(), detail, 50);
    }

    /** After a bureau submission, when automatic events are on. */
    public void afterSubmit(String tenant, String requestId) {
        chain(tenant, requestId, "BUREAU_ACCEPTED", "CARD_PRODUCED");
    }

    /** After a courier dispatch, when automatic events are on. */
    public void afterDispatch(String tenant, String requestId) {
        chain(tenant, requestId, "DISPATCHED", "DELIVERED");
    }

    private void chain(String tenant, String requestId, String first, String second) {
        AutoRule rule = auto(tenant);
        if (!Boolean.TRUE.equals(rule.autoEvents())) {
            return;
        }
        long delay = rule.delayMs() == null ? 1500 : rule.delayMs();
        callbacks.later(() -> {
            if (tryTrigger(tenant, requestId, first)) {
                callbacks.later(() -> tryTrigger(tenant, requestId, second), delay);
            }
        }, delay);
    }

    private boolean tryTrigger(String tenant, String requestId, String type) {
        try {
            trigger(tenant, requestId, type, null);
            return true;
        } catch (MockException notPossibleAnyMore) {
            return false;
        }
    }
}
