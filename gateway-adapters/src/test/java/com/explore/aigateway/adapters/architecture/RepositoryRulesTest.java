// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.data.repository.PagingAndSortingRepository;
import org.springframework.data.repository.Repository;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * The tenant-isolation rules that can be checked statically.
 */
@DisplayName("Repository rules (tenant isolation)")
class RepositoryRulesTest {

    private static JavaClasses adapters;

    @BeforeAll
    static void load() {
        adapters = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.explore.aigateway.adapters");
    }

    @Test
    @DisplayName("no repository inherits tenant-blind CRUD methods")
    void noCrudRepositories() {
        noClasses().should().beAssignableTo(JpaRepository.class)
                .orShould().beAssignableTo(CrudRepository.class)
                .orShould().beAssignableTo(ListCrudRepository.class)
                .orShould().beAssignableTo(PagingAndSortingRepository.class)
                .because("they inherit findById/findAll/deleteById, which take no tenant")
                .check(adapters);
    }

    @Test
    @DisplayName("every find/count/delete/update method on a repository takes the tenant first")
    void readsAreTenantScoped() {
        classes().that().areInterfaces().and().areAssignableTo(Repository.class)
                .should(new ArchCondition<JavaClass>("declare tenantId as the first parameter of every query method") {
                    @Override
                    public void check(JavaClass repository, ConditionEvents events) {
                        for (JavaMethod method : repository.getMethods()) {
                            String name = method.getName();
                            boolean query = name.startsWith("find") || name.startsWith("count")
                                    || name.startsWith("delete") || name.startsWith("finish")
                                    || name.startsWith("exists");
                            if (!query) {
                                continue;
                            }
                            boolean ok = name.contains("ByTenantId") || firstParamIsTenant(method);
                            if (!ok) {
                                events.add(SimpleConditionEvent.violated(method,
                                        method.getFullName() + " is not tenant-scoped"));
                            }
                        }
                    }
                })
                .check(adapters);
    }

    private static boolean firstParamIsTenant(JavaMethod method) {
        var params = method.reflect().getParameters();
        if (params.length == 0) {
            return false;
        }
        var annotation = params[0].getAnnotation(org.springframework.data.repository.query.Param.class);
        return annotation != null && annotation.value().equals("tenantId");
    }
}
