package com.explore.aigateway.core.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Calendar;
import java.util.Date;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

/**
 * Enforces ADR-17: gateway-core contains domain types, ports, policies and the
 * budget state machine, and compiles with no Spring, JPA, Redis client or
 * provider SDK on the classpath.
 *
 * <p>This test existing is what turns "framework-independent governance" from a
 * claim in a document into a property the build checks. When it fails, the
 * signal is not "a test broke" — it is that a governance concern has quietly
 * become a plumbing concern, and the code that triggered it belongs in
 * gateway-adapters instead.
 *
 * <p>Deliberately written before there is anything in core to violate it. A rule
 * added after the violation exists is a rule that has already failed once,
 * silently.
 *
 * <p>Note on {@code allowEmptyShould(true)}: at increment 0.2 gateway-core has
 * no production classes, and ArchUnit fails rules evaluated against an empty
 * set by default. That allowance is temporary scaffolding and should be removed
 * once core holds real types — leaving it in permanently would let the whole
 * suite pass vacuously if the import path were ever misconfigured.
 */
@DisplayName("gateway-core is framework-free (ADR-17)")
class CoreIsFrameworkFreeTest {

    private static final String CORE_PACKAGE = "com.explore.aigateway.core";

    private static JavaClasses coreClasses;

    @BeforeAll
    static void importCoreClasses() {
        coreClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
                .importPackages(CORE_PACKAGE);
    }

    @Test
    @DisplayName("no Spring on the classpath")
    void coreDoesNotDependOnSpring() {
        ArchRule rule = noClasses()
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework..")
                .because("ADR-13/ADR-17: governance policy must be expressible and "
                        + "testable with no application context present. An advisor, "
                        + "annotation or context type appearing here means policy has "
                        + "leaked toward the framework.")
                .allowEmptyShould(true);

        rule.check(coreClasses);
    }

    @Test
    @DisplayName("no persistence API")
    void coreDoesNotDependOnPersistenceApi() {
        ArchRule rule = noClasses()
                .should().dependOnClassesThat().resideInAnyPackage(
                        "jakarta.persistence..",
                        "javax.persistence..",
                        "org.hibernate..",
                        "org.springframework.data..",
                        "org.flywaydb..")
                .because("ADR-17: core owns ports; every persistence implementation "
                        + "lives in gateway-adapters. An entity annotation here makes "
                        + "the domain model a database model.")
                .allowEmptyShould(true);

        rule.check(coreClasses);
    }

    @Test
    @DisplayName("no Redis client")
    void coreDoesNotDependOnRedisClient() {
        ArchRule rule = noClasses()
                .should().dependOnClassesThat().resideInAnyPackage(
                        "redis..",
                        "io.lettuce..")
                .because("ADR-11: Redis is a repaired projection, not authority. "
                        + "Core decides budget outcomes; it does not know where the "
                        + "projection lives.")
                .allowEmptyShould(true);

        rule.check(coreClasses);
    }

    @Test
    @DisplayName("no provider SDK")
    void coreDoesNotDependOnProviderSdk() {
        ArchRule rule = noClasses()
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.openai..",
                        "com.anthropic..",
                        "software.amazon.awssdk..",
                        "com.azure..")
                .because("ADR-6/ADR-10: core routes by capability and never names a "
                        + "provider. A provider type here makes the abstraction "
                        + "whatever that one provider happens to do.")
                .allowEmptyShould(true);

        rule.check(coreClasses);
    }

    @Test
    @DisplayName("no JSON binding library")
    void coreDoesNotDependOnJsonBinding() {
        ArchRule rule = noClasses()
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.fasterxml.jackson..",
                        "com.google.gson..")
                .because("Serialisation is a transport concern. Keeping it out of core "
                        + "is also what confines the Jackson 2 to 3 migration to "
                        + "adapters and api when this project moves to Spring Boot 4.")
                .allowEmptyShould(true);

        rule.check(coreClasses);
    }

    @Test
    @DisplayName("no floating point in cost, budget or pricing packages")
    void moneyIsNeverFloatingPoint() {
        ArchRule rule = noFields()
                .that().areDeclaredInClassesThat().resideInAnyPackage(
                        CORE_PACKAGE + ".cost..",
                        CORE_PACKAGE + ".budget..",
                        CORE_PACKAGE + ".pricing..")
                .should().haveRawType(double.class)
                .orShould().haveRawType(float.class)
                .orShould().haveRawType(Double.class)
                .orShould().haveRawType(Float.class)
                .because("NFR-08: BigDecimal throughout. Floating point rounding drift "
                        + "does not show up on one row — it shows up in aggregate, "
                        + "months later, in a number someone is being billed for.")
                .allowEmptyShould(true);

        rule.check(coreClasses);
    }

    @Test
    @DisplayName("no legacy date types")
    void coreDoesNotUseLegacyDateTypes() {
        ArchRule rule = noClasses()
                .should().dependOnClassesThat().belongToAnyOf(Date.class, Calendar.class)
                .because("Clock policy: UTC everywhere, java.time only. Date and "
                        + "Calendar carry an implicit default timezone, which is "
                        + "exactly the ambiguity budget windows cannot tolerate.")
                .allowEmptyShould(true);

        rule.check(coreClasses);
    }
}
