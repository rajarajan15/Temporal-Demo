package com.occlet.issuance.worker;

import com.occlet.issuance.activities.CardActivitiesImpl;
import com.occlet.issuance.activities.HelloActivitiesImpl;
import com.occlet.issuance.activities.ReconciliationActivitiesImpl;
import com.occlet.issuance.activities.api.CardActivities;
import com.occlet.issuance.activities.api.HelloActivities;
import com.occlet.issuance.activities.api.ReconciliationActivities;
import com.occlet.issuance.activities.PhysicalCardActivitiesImpl;
import com.occlet.issuance.activities.api.PhysicalCardActivities;
import com.occlet.issuance.adapters.http.HttpCardLifecycleAdapter;
import com.occlet.issuance.adapters.http.HttpCardProcessorAdapter;
import com.occlet.issuance.adapters.http.HttpCoreBankingAdapter;
import com.occlet.issuance.adapters.http.HttpFulfilmentAdapter;
import com.occlet.issuance.adapters.http.HttpScreeningAdapter;
import com.occlet.issuance.adapters.http.HttpKycAdapter;
import com.occlet.issuance.adapters.http.HttpNotificationAdapter;
import com.occlet.issuance.adapters.http.JsonHttpClient;
import com.occlet.issuance.engine.PlatformDataConverter;
import com.occlet.issuance.ports.PlatformRecordsPort;
import io.temporal.client.WorkflowClient;
import io.temporal.common.converter.DataConverter;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class WorkerApplication {
    public static void main(String[] args) {
        SpringApplication.run(WorkerApplication.class, args);
    }

    /** Shared with the other process, so either can be upgraded first (amendment A21). */
    @Bean
    DataConverter platformDataConverter() {
        return PlatformDataConverter.create();
    }

    @Bean
    HelloActivities helloActivities() {
        return new HelloActivitiesImpl();
    }

    @Bean
    JsonHttpClient mockHttpClient(
            @Value("${issuance.mocks.base-url}") String baseUrl,
            @Value("${issuance.mocks.request-timeout}") Duration requestTimeout) {
        return new JsonHttpClient(baseUrl, requestTimeout);
    }

    @Bean
    CardActivities cardActivities(JsonHttpClient client) {
        return new CardActivitiesImpl(
                new HttpKycAdapter(client),
                new HttpCardProcessorAdapter(client),
                new HttpNotificationAdapter(client));
    }

    /** Physical card journeys: every partner behind its own port and HTTP adapter. */
    @Bean
    PhysicalCardActivities physicalCardActivities(JsonHttpClient client,
            @Value("${issuance.physical.print-chunk-pause-ms:400}") long printChunkPauseMs) {
        HttpScreeningAdapter screening = new HttpScreeningAdapter(client);
        HttpFulfilmentAdapter fulfilment = new HttpFulfilmentAdapter(client);
        return new PhysicalCardActivitiesImpl(
                new HttpKycAdapter(client),
                new HttpCoreBankingAdapter(client),
                screening,
                screening,
                new HttpCardLifecycleAdapter(client),
                fulfilment,
                fulfilment,
                fulfilment,
                new HttpNotificationAdapter(client),
                printChunkPauseMs);
    }

    @Bean
    PlatformRecordsPort platformRecords(WorkflowClient workflowClient) {
        return new TemporalPlatformRecords(workflowClient);
    }

    @Bean
    ReconciliationActivities reconciliationActivities(JsonHttpClient client, PlatformRecordsPort platformRecords) {
        return new ReconciliationActivitiesImpl(new HttpCardProcessorAdapter(client), platformRecords);
    }
}
