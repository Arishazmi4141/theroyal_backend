package com.theroyal.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.security.access.expression.SecurityExpressionRoot;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Phase 8, CLAUDE.md §18 "every endpoint × role": every endpoint of the API with what ADMIN and
 * EMPLOYEE may call, worked out from its {@code @PreAuthorize} expression and the seeded role
 * permissions ({@link PermissionCatalogueIT} proves the seed equals these lists). The result must
 * equal the reviewed file {@code security/endpoint-matrix.txt}, so a changed permission on any
 * endpoint is a visible, reviewed change; and it must keep the rules of docs/04 that hold for whole
 * areas (weekly and monthly loans, business financials, settings, audit: admin only).
 *
 * <p>No database: the controllers are read by reflection. That the annotations are enforced at run
 * time is shown by the 403 checks of the module ITs and by {@code EndpointEnforcementIT}.
 */
class EndpointPermissionMatrixTest {

  static final Path MATRIX = Path.of("src/test/resources/security/endpoint-matrix.txt");
  static final Path ACTUAL = Path.of("target/endpoint-matrix.actual.txt");

  record Endpoint(String verb, String path, String expression, boolean admin, boolean employee) {
    String line() {
      return "%-6s %-62s ADMIN=%s EMPLOYEE=%s  %s"
          .formatted(verb, path, yesNo(admin), yesNo(employee), expression);
    }

    static String yesNo(boolean b) {
      return b ? "yes" : "no ";
    }
  }

  static List<Endpoint> endpoints;

  @BeforeAll
  static void readControllers() throws ClassNotFoundException {
    Authentication admin = authentication(PermissionCatalogueIT.constants());
    Authentication employee = authentication(PermissionCatalogueIT.EMPLOYEE_PERMISSIONS);
    var scanner = new ClassPathScanningCandidateComponentProvider(false);
    scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
    List<Endpoint> found = new ArrayList<>();
    for (BeanDefinition bean : scanner.findCandidateComponents("com.theroyal")) {
      Class<?> type = Class.forName(bean.getBeanClassName());
      // Only the application's controllers: test probes live in test-classes.
      if (type.getProtectionDomain()
          .getCodeSource()
          .getLocation()
          .toString()
          .contains("test-classes")) {
        continue;
      }
      RequestMapping base = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
      String[] prefixes = base == null || base.path().length == 0 ? new String[] {""} : base.path();
      for (Method method : type.getDeclaredMethods()) {
        RequestMapping mapping =
            AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
        if (mapping == null) continue;
        String expression = expression(type, method);
        String[] paths = mapping.path().length == 0 ? new String[] {""} : mapping.path();
        for (var verb : mapping.method()) {
          for (String prefix : prefixes) {
            for (String path : paths) {
              found.add(
                  new Endpoint(
                      verb.name(),
                      prefix + path,
                      expression,
                      allows(expression, admin),
                      allows(expression, employee)));
            }
          }
        }
      }
    }
    found.sort((a, b) ->
        a.path().equals(b.path()) ? a.verb().compareTo(b.verb()) : a.path().compareTo(b.path()));
    endpoints = found;
  }

  @Test
  void matrixEqualsTheReviewedFile() throws IOException {
    String actual = endpoints.stream().map(Endpoint::line).collect(Collectors.joining("\n")) + "\n";
    Files.createDirectories(ACTUAL.getParent());
    Files.writeString(ACTUAL, actual, StandardCharsets.UTF_8);
    String reviewed = Files.exists(MATRIX) ? Files.readString(MATRIX, StandardCharsets.UTF_8) : "";
    assertThat(actual)
        .as(
            "The endpoint permission matrix changed. Review %s and, if every change is intended,"
                + " copy it to %s",
            ACTUAL, MATRIX)
        .isEqualTo(reviewed.replace("\r\n", "\n"));
  }

  @Test
  void everyEndpointIsUnderTheApiAndAppearsOnce() {
    assertThat(endpoints).isNotEmpty();
    assertThat(endpoints).allSatisfy(e -> assertThat(e.path()).startsWith("/api/v1/"));
    Set<String> keys = new TreeSet<>();
    assertThat(endpoints).allSatisfy(e -> assertThat(keys.add(e.verb() + " " + e.path())).isTrue());
  }

  @Test
  void onlySignInRefreshAndPasswordResetArePublic() {
    assertThat(
            endpoints.stream()
                .filter(e -> e.expression().equals("PUBLIC"))
                .map(e -> e.verb() + " " + e.path())
                .toList())
        .containsExactlyInAnyOrder(
            "POST /api/v1/auth/login",
            "POST /api/v1/auth/refresh",
            "POST /api/v1/auth/reset-token/validate",
            "POST /api/v1/auth/reset-password");
  }

  /** docs/04 §2: areas that no collector may reach, whatever the endpoint. */
  @Test
  void collectorsNeverReachAdminAreas() {
    List<String> adminOnly =
        List.of(
            "/api/v1/loans/weekly",
            "/api/v1/loans/monthly",
            "/api/v1/employees",
            "/api/v1/expenses",
            "/api/v1/expense-categories",
            "/api/v1/cash",
            "/api/v1/ledger",
            "/api/v1/reports",
            "/api/v1/audit-logs",
            "/api/v1/settings",
            "/api/v1/holidays",
            "/api/v1/loan-products",
            "/api/v1/jobs",
            "/api/v1/reconciliation",
            "/api/v1/dashboard/admin",
            "/api/v1/renewals",
            "/api/v1/recoveries");
    List<String> reachable =
        endpoints.stream()
            .filter(Endpoint::employee)
            .filter(e -> adminOnly.stream().anyMatch(p -> e.path().startsWith(p)))
            .map(Endpoint::line)
            .toList();
    assertThat(reachable).as("collector can reach an admin-only area").isEmpty();
  }

  /** A collector's own views live under /me; elsewhere only the few shared, scope-checked reads. */
  @Test
  void collectorEndpointsOutsideMeAreTheScopeCheckedOnes() {
    Set<String> outsideMe =
        endpoints.stream()
            .filter(Endpoint::employee)
            .filter(e -> !e.path().startsWith("/api/v1/me/") && !e.path().equals("/api/v1/me"))
            .filter(e -> !e.path().startsWith("/api/v1/auth/"))
            .map(e -> e.verb() + " " + e.path())
            .collect(Collectors.toCollection(TreeSet::new));
    // Each of these looks the record up through ScopeGuard (404 outside the collector's
    // assignments, D-10/D-48); the module ITs check that.
    assertThat(outsideMe)
        .allSatisfy(k ->
            assertThat(k)
                .matches("(GET|POST) /api/v1/(loans|collections|topups|dashboard/me)(/.*)?"));
  }

  @Test
  void theAdministratorCanCallEverything() {
    List<String> denied =
        endpoints.stream().filter(e -> !e.admin()).map(e -> e.verb() + " " + e.path()).toList();
    // ADMIN holds every permission (V2 seed), so nothing may be refused to it.
    assertThat(denied).isEmpty();
  }

  static String expression(Class<?> type, Method method) {
    if (method.isAnnotationPresent(PublicEndpoint.class)) return "PUBLIC";
    PreAuthorize pre = AnnotatedElementUtils.findMergedAnnotation(method, PreAuthorize.class);
    if (pre == null) pre = AnnotatedElementUtils.findMergedAnnotation(type, PreAuthorize.class);
    // ArchitectureTest already refuses an endpoint without either annotation.
    return pre == null ? "NONE" : pre.value();
  }

  static boolean allows(String expression, Authentication auth) {
    if (expression.equals("PUBLIC")) return true;
    if (expression.equals("NONE")) return false;
    var root = new SecurityExpressionRoot(auth) {};
    var context = new StandardEvaluationContext(root);
    Boolean result =
        new SpelExpressionParser().parseExpression(expression).getValue(context, Boolean.class);
    return Boolean.TRUE.equals(result);
  }

  static Authentication authentication(Collection<String> permissions) {
    return new UsernamePasswordAuthenticationToken(
        "matrix", null, permissions.stream().map(SimpleGrantedAuthority::new).toList());
  }
}
