package com.theroyal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.theroyal.support.IntegrationTest;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Phase 8, the run-time half of {@link EndpointPermissionMatrixTest}: on the real application
 * context (security proxies included),
 *
 * <ul>
 *   <li>every endpoint the matrix refuses to a collector throws {@link AccessDeniedException} when
 *       a collector calls it, before the method body runs (so nothing is read or written), and
 *   <li>every endpoint that is not public answers 401 {@code UNAUTHENTICATED} without a token.
 * </ul>
 *
 * Nothing is committed (OD-6): refused calls never reach a service and the test transaction is
 * rolled back anyway.
 */
class EndpointEnforcementIT extends IntegrationTest {

  @Autowired ApplicationContext context;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping mappings;

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void everyEndpointRefusedToACollectorIsRefusedAtRunTime() throws Exception {
    var collector =
        new AuthenticatedUser(
            -1L,
            UUID.randomUUID(),
            "EMPLOYEE",
            Set.copyOf(PermissionCatalogueIT.EMPLOYEE_PERMISSIONS),
            false);
    var auth =
        new UsernamePasswordAuthenticationToken(
            collector,
            null,
            PermissionCatalogueIT.EMPLOYEE_PERMISSIONS.stream()
                .map(SimpleGrantedAuthority::new)
                .toList());
    var employee =
        EndpointPermissionMatrixTest.authentication(PermissionCatalogueIT.EMPLOYEE_PERMISSIONS);

    List<String> notRefused = new ArrayList<>();
    int refused = 0;
    for (HandlerMethod handler : mappings.getHandlerMethods().values()) {
      Method method = handler.getMethod();
      Class<?> type = handler.getBeanType();
      if (!type.getPackageName().startsWith("com.theroyal")) continue;
      String expression = EndpointPermissionMatrixTest.expression(type, method);
      if (EndpointPermissionMatrixTest.allows(expression, employee)) continue;
      Object bean = context.getBean((String) handler.getBean());
      SecurityContextHolder.getContext().setAuthentication(auth);
      try {
        method.invoke(bean, defaults(method.getParameterTypes()));
        notRefused.add(type.getSimpleName() + "." + method.getName() + " (ran)");
      } catch (InvocationTargetException e) {
        if (e.getCause() instanceof AccessDeniedException) {
          refused++;
        } else {
          notRefused.add(type.getSimpleName() + "." + method.getName() + " → " + e.getCause());
        }
      } finally {
        SecurityContextHolder.clearContext();
      }
    }
    assertThat(notRefused).as("endpoints a collector reached").isEmpty();
    assertThat(refused).isGreaterThan(100);
  }

  @Test
  void everyEndpointThatIsNotPublicNeedsASignIn() throws Exception {
    List<String> wrong = new ArrayList<>();
    int checked = 0;
    for (var entry : mappings.getHandlerMethods().entrySet()) {
      HandlerMethod handler = entry.getValue();
      if (!handler.getBeanType().getPackageName().startsWith("com.theroyal")) continue;
      if (handler.getMethod().isAnnotationPresent(PublicEndpoint.class)) continue;
      RequestMappingInfo info = entry.getKey();
      for (String pattern : info.getPatternValues()) {
        String path = pattern.replaceAll("\\{[^}]+}", "x1");
        for (var verb : info.getMethodsCondition().getMethods()) {
          var result =
              mvc.perform(
                      request(HttpMethod.valueOf(verb.name()), path)
                          .header("Origin", "http://localhost"))
                  .andReturn()
                  .getResponse();
          checked++;
          if (result.getStatus() != 401
              || !result.getContentAsString().contains("\"UNAUTHENTICATED\"")) {
            wrong.add(verb + " " + pattern + " → " + result.getStatus());
          }
        }
      }
    }
    assertThat(wrong).as("endpoints answering without a sign-in").isEmpty();
    assertThat(checked).isGreaterThan(150);
  }

  static Object[] defaults(Class<?>[] types) {
    Object[] args = new Object[types.length];
    for (int i = 0; i < types.length; i++) {
      Class<?> t = types[i];
      if (!t.isPrimitive()) continue;
      if (t == boolean.class) args[i] = false;
      else if (t == long.class) args[i] = 0L;
      else if (t == int.class) args[i] = 0;
      else if (t == short.class) args[i] = (short) 0;
      else if (t == byte.class) args[i] = (byte) 0;
      else if (t == char.class) args[i] = '\0';
    }
    return args;
  }
}
