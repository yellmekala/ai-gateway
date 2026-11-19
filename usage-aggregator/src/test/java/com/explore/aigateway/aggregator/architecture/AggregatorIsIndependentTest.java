// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** The aggregator shares a contract with the gateway, never code. */
class AggregatorIsIndependentTest {

    private final JavaClasses main = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.explore.aigateway.aggregator");

    @Test
    void importsNothingFromTheGateway() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                "com.explore.aigateway.core..", "com.explore.aigateway.adapters..",
                "com.explore.aigateway.api..", "com.explore.aigateway.eval..").check(main);
    }

    @Test
    void usesNoReactiveWebAndNoSpringKafka() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                "org.springframework.web.reactive..", "reactor..", "org.springframework.kafka..").check(main);
    }

    @Test
    void theEventParserKnowsNothingOfSpringOrTheDatabase() {
        noClasses().that().resideInAPackage("..aggregator.event..").should().dependOnClassesThat()
                .resideInAnyPackage("org.springframework..", "java.sql..").check(main);
    }
}
