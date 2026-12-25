package com.theroyal.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.library.GeneralCodingRules;
import java.math.BigDecimal;
import java.util.Set;

/**
 * Rules that keep the codebase honest as it grows (CLAUDE.md §17–18). Rules about layers that do
 * not exist yet are allowed to be empty until Phase 6 adds them.
 */
@AnalyzeClasses(packages = "com.theroyal", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  private static final Set<String> FLOATING =
      Set.of("double", "float", "java.lang.Double", "java.lang.Float");

  @ArchTest
  static final ArchRule noFloatingPointFields =
      fields()
          .should()
          .notHaveRawType(double.class)
          .andShould()
          .notHaveRawType(float.class)
          .andShould()
          .notHaveRawType(Double.class)
          .andShould()
          .notHaveRawType(Float.class)
          .because("money and rates are BigDecimal; floating point is banned (CLAUDE.md §0.8)")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule noFloatingPointReturnTypes =
      methods()
          .should()
          .notHaveRawReturnType(double.class)
          .andShould()
          .notHaveRawReturnType(float.class)
          .andShould()
          .notHaveRawReturnType(Double.class)
          .andShould()
          .notHaveRawReturnType(Float.class)
          .because("floating point is banned in this codebase")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule noFloatingPointParameters =
      noMethods()
          .should()
          .haveRawParameterTypes(
              com.tngtech.archunit.base.DescribedPredicate.describe(
                  "containing a floating-point type",
                  (java.util.List<JavaClass> params) ->
                      params.stream().anyMatch(p -> FLOATING.contains(p.getName()))))
          .because("floating point is banned in this codebase")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule noBigDecimalFromDouble =
      noClasses()
          .should()
          .callConstructor(BigDecimal.class, double.class)
          .orShould()
          .callMethod(BigDecimal.class, "valueOf", double.class)
          .because(
              "new BigDecimal(0.1) carries binary rounding error; build from strings or longs");

  @ArchTest
  static final ArchRule noFieldInjection = GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION;

  @ArchTest
  static final ArchRule noStandardStreams =
      GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;

  @ArchTest
  static final ArchRule noJavaUtilLogging =
      GeneralCodingRules.NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING;

  @ArchTest
  static final ArchRule controllersNeverTouchEntities =
      noClasses()
          .that()
          .areAnnotatedWith(org.springframework.web.bind.annotation.RestController.class)
          .should()
          .dependOnClassesThat()
          .areAnnotatedWith(jakarta.persistence.Entity.class)
          .because("controllers take and return DTOs only (CLAUDE.md §10)")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule controllersNeverUseRepositories =
      noClasses()
          .that()
          .areAnnotatedWith(org.springframework.web.bind.annotation.RestController.class)
          .should()
          .dependOnClassesThat()
          .areAssignableTo(org.springframework.data.repository.Repository.class)
          .because("controllers are thin; services own data access and transactions")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule everyEndpointDeclaresItsPermission =
      methods()
          .that()
          .areDeclaredInClassesThat()
          .areAnnotatedWith(org.springframework.web.bind.annotation.RestController.class)
          .and()
          .areMetaAnnotatedWith(org.springframework.web.bind.annotation.RequestMapping.class)
          .should()
          .beAnnotatedWith(org.springframework.security.access.prepost.PreAuthorize.class)
          .orShould()
          .beAnnotatedWith(com.theroyal.security.PublicEndpoint.class)
          .because(
              "every endpoint is protected by a permission unless deliberately public (docs/08 §3)")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule endpointsCheckPermissionsNotRoleNames =
      methods()
          .that()
          .areAnnotatedWith(org.springframework.security.access.prepost.PreAuthorize.class)
          .should(
              new com.tngtech.archunit.lang.ArchCondition<
                  com.tngtech.archunit.core.domain.JavaMethod>(
                  "use hasAuthority / hasAnyAuthority only") {
                @Override
                public void check(
                    com.tngtech.archunit.core.domain.JavaMethod method,
                    com.tngtech.archunit.lang.ConditionEvents events) {
                  String expression =
                      method
                          .getAnnotationOfType(
                              org.springframework.security.access.prepost.PreAuthorize.class)
                          .value();
                  if (expression.contains("hasRole") || expression.contains("hasAnyRole")) {
                    events.add(
                        com.tngtech.archunit.lang.SimpleConditionEvent.violated(
                            method, method.getFullName() + " checks a role name: " + expression));
                  }
                }
              })
          .because("permissions can be regrouped into new roles without code changes (docs/04 §1)")
          .allowEmptyShould(true);
}
