package com.occlet.issuance.api;

import com.occlet.issuance.contracts.DecisionMode;
import com.occlet.issuance.contracts.JourneyPolicy;
import com.occlet.issuance.contracts.TenantSettings;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The tenant registry and per-tenant settings. Settings are passed into workflows as input, so
 * workflows never read configuration themselves.
 *
 * @param cardTypes which card types the API accepts. Virtual issuance is switched off for the
 *     physical card demo; turning it back on brings the virtual path back unchanged (conflict K12)
 * @param partners where the API reads card state and checks OTPs (temporary, amendments A17 and A18)
 */
@ConfigurationProperties("issuance")
record IssuanceProperties(String taskQueue, Map<String, Tenant> tenants, Webhooks webhooks, CardTypes cardTypes,
        Partners partners) {

    record Tenant(Integer confirmationTimeoutSeconds, Physical physical) {}

    /** Physical journey policy, in seconds where it is a wait. Unset values take JourneyPolicy defaults. */
    record Physical(
            DecisionMode defaultDecisionMode,
            Integer customerResponseSeconds,
            Integer partnerWaitSeconds,
            Integer activationWindowSeconds,
            Integer reminderSeconds,
            Integer otpConsentWindowSeconds,
            Integer controlsWindowSeconds,
            Integer firstUseWaitSeconds,
            Integer holdingPeriodSeconds,
            Integer maxDeliveryAttempts,
            Integer maxRemakes,
            Integer maxOtpAttempts,
            Integer renewalLeadSeconds,
            Boolean pinCarryOver,
            Long issueFeeMinor,
            Long replacementFeeMinor) {}

    record Webhooks(String secret) {}

    record CardTypes(Boolean virtualEnabled) {}

    record Partners(String baseUrl) {}

    boolean isTenant(String tenantId) {
        return tenantId != null && tenants.containsKey(tenantId);
    }

    TenantSettings settingsFor(String tenantId) {
        Tenant tenant = tenants.get(tenantId);
        return new TenantSettings(tenant == null ? null : tenant.confirmationTimeoutSeconds());
    }

    boolean virtualEnabled() {
        return cardTypes != null && Boolean.TRUE.equals(cardTypes.virtualEnabled());
    }

    String partnersBaseUrl() {
        return partners == null || partners.baseUrl() == null ? "http://127.0.0.1:8091" : partners.baseUrl();
    }

    JourneyPolicy policyFor(String tenantId) {
        Tenant tenant = tenants.get(tenantId);
        Physical p = tenant == null ? null : tenant.physical();
        if (p == null) {
            return JourneyPolicy.defaults();
        }
        return new JourneyPolicy(p.customerResponseSeconds(), p.partnerWaitSeconds(), p.activationWindowSeconds(),
                p.reminderSeconds(), p.otpConsentWindowSeconds(), p.controlsWindowSeconds(), p.firstUseWaitSeconds(),
                p.holdingPeriodSeconds(), p.maxDeliveryAttempts(), p.maxRemakes(), p.maxOtpAttempts(), p.renewalLeadSeconds(),
                p.pinCarryOver(), p.issueFeeMinor(), p.replacementFeeMinor()).resolved();
    }

    DecisionMode defaultModeFor(String tenantId) {
        Tenant tenant = tenants.get(tenantId);
        return tenant == null || tenant.physical() == null || tenant.physical().defaultDecisionMode() == null
                ? DecisionMode.ASK : tenant.physical().defaultDecisionMode();
    }
}
