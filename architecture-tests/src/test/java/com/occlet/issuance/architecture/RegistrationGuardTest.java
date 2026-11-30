package com.occlet.issuance.architecture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.occlet.issuance.contracts.SearchAttributeNames;
import com.occlet.issuance.contracts.WorkflowTypes;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.temporal.activity.ActivityInterface;
import io.temporal.workflow.WorkflowInterface;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Guards for the things that break silently (plan 3.6): a workflow or activity that is never
 * registered, a search attribute the dev server does not know, a card-issuing workflow that
 * reconciliation does not read.
 */
class RegistrationGuardTest {
    private static final Path ROOT = Path.of("..");

    private static final List<JavaClass> CLASSES = new ArrayList<>(new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.occlet.issuance").stream().toList());

    @Test
    void everyWorkflowImplementationIsRegisteredWithTheWorker() throws Exception {
        String worker = Files.readString(ROOT.resolve("worker-app/src/main/resources/application.yml"));
        for (JavaClass type : CLASSES) {
            boolean implementsWorkflow = !type.isInterface() && type.getAllRawInterfaces().stream()
                    .anyMatch(i -> i.isAnnotatedWith(WorkflowInterface.class));
            if (implementsWorkflow) {
                assertTrue(worker.contains(type.getName()), type.getName() + " is not registered in worker application.yml");
            }
        }
    }

    @Test
    void everyActivityImplementationIsAWorkerBean() throws Exception {
        String worker = Files.readString(ROOT.resolve("worker-app/src/main/java/com/occlet/issuance/worker/WorkerApplication.java"));
        String config = Files.readString(ROOT.resolve("worker-app/src/main/resources/application.yml"));
        for (JavaClass type : CLASSES) {
            boolean implementsActivity = !type.isInterface() && type.getAllRawInterfaces().stream()
                    .anyMatch(i -> i.isAnnotatedWith(ActivityInterface.class));
            if (implementsActivity) {
                String bean = type.getSimpleName().replace("Impl", "");
                bean = Character.toLowerCase(bean.charAt(0)) + bean.substring(1);
                assertTrue(worker.contains(type.getSimpleName()), type.getName() + " has no bean in WorkerApplication");
                assertTrue(config.contains("- " + bean), bean + " is not listed under activity-beans");
            }
        }
    }

    @Test
    void everySearchAttributeIsRegisteredWhereverTemporalStarts() throws Exception {
        String dev = Files.readString(ROOT.resolve("infra/scripts/start-temporal.cmd"));
        String scenarios = Files.readString(ROOT.resolve("infra/scripts/run-scenarios.ps1"));
        String register = Files.readString(ROOT.resolve("infra/scripts/register-search-attributes.cmd"));
        for (String name : SearchAttributeNames.ALL) {
            assertTrue(register.matches("(?s).*[( ]" + name + "[ )].*"), name + " missing in register-search-attributes.cmd");
            assertTrue(dev.contains("--search-attribute " + name + "=Keyword"), name + " missing in start-temporal.cmd");
            assertTrue(scenarios.contains("'" + name + "=Keyword'"), name + " missing in run-scenarios.ps1");
        }
    }

    @Test
    void reconciliationReadsEveryCardIssuingWorkflow() throws Exception {
        String records = Files.readString(ROOT.resolve(
                "worker-app/src/main/java/com/occlet/issuance/worker/TemporalPlatformRecords.java"));
        assertTrue(records.contains("WorkflowTypes.CARD_ISSUING"));
        for (String type : List.of(WorkflowTypes.PHYSICAL_CARD, WorkflowTypes.CARD_REPLACEMENT, WorkflowTypes.PHYSICAL_REISSUE,
                WorkflowTypes.CARD_RENEWAL, WorkflowTypes.VIRTUAL_CARD)) {
            assertTrue(WorkflowTypes.CARD_ISSUING.contains(type), type + " missing from CARD_ISSUING");
        }
    }
}
