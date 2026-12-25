package com.theroyal.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.theroyal.user.entity.Role;
import com.theroyal.user.entity.User;
import com.theroyal.user.repository.RoleRepository;
import com.theroyal.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.annotation.Transactional;

/**
 * Base for integration tests against the real database (owner decisions OD-5/OD-6: the Neon
 * production branch). <strong>Every test runs in a transaction that is rolled back</strong>, so no
 * test row is ever committed. Requests go through MockMvc on the test thread, so the application's
 * own transactions join the test transaction. Never use a real HTTP port for writes: that would
 * commit.
 *
 * <p>{@link #call} flushes and clears the persistence context around each request, so every request
 * starts from the database state like it does in production (one transaction per request).
 */
@SpringBootTest
@org.springframework.context.annotation.Import(InMemoryPhotoStorage.Config.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
public abstract class IntegrationTest {

  @DynamicPropertySource
  static void secrets(DynamicPropertyRegistry registry) {
    registry.add("app.security.jwt.secret", TestSecrets::jwtSecret);
  }

  @Autowired protected MockMvc mvc;
  @Autowired protected EntityManager em;
  @Autowired protected JdbcTemplate jdbc;
  @Autowired protected ObjectMapper json;
  @Autowired protected UserRepository users;
  @Autowired protected RoleRepository roles;
  @Autowired protected PasswordEncoder passwordEncoder;

  /**
   * Set by a test that leaves the database inconsistent on purpose without a refused statement (it
   * is rolled back anyway), so the commit checks below are not run.
   */
  protected boolean skipCommitChecks;

  /**
   * {@code -Dit.dryRunSql=<file>}: runs a migration that is not applied yet inside each test
   * transaction (rolled back), so it can be tried before Flyway applies it for good (D-114).
   */
  @org.junit.jupiter.api.BeforeEach
  void dryRunMigration() throws java.io.IOException {
    String path = System.getProperty("it.dryRunSql");
    if (path != null) {
      jdbc.execute(java.nio.file.Files.readString(java.nio.file.Path.of(path)));
    }
  }

  /**
   * Runs the deferred checks a commit would run (ledger balance, schedules, waivers, …), so a test
   * whose transaction is rolled back still proves its data would have committed.
   */
  @org.junit.jupiter.api.AfterEach
  void commitChecks() {
    if (skipCommitChecks) {
      return;
    }
    // A test that ends on a statement the database refused leaves its transaction aborted:
    // it could never commit, so there is nothing left to check (and nothing can be flushed).
    try {
      jdbc.execute("SELECT 1");
    } catch (RuntimeException e) {
      if (aborted(e)) {
        return;
      }
      throw e;
    }
    em.flush();
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  /** pgjdbc chains the refused statement's error as the cause, so look at the whole chain. */
  private static boolean aborted(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof java.sql.SQLException sql && "25P02".equals(sql.getSQLState())) {
        return true;
      }
    }
    return false;
  }

  protected ResultActions call(RequestBuilder request) throws Exception {
    em.flush();
    em.clear();
    ResultActions result = mvc.perform(request);
    em.flush();
    em.clear();
    return result;
  }

  protected JsonNode body(ResultActions result) throws Exception {
    MvcResult r = result.andReturn();
    return json.readTree(r.getResponse().getContentAsString());
  }

  /** A fresh user with a unique {@code it-…} username, visible to the following requests. */
  protected User createUser(String roleCode, String password, boolean mustChangePassword) {
    Role role = roles.findByCode(roleCode).orElseThrow();
    String username =
        "it-"
            + UUID.randomUUID()
                .toString()
                .replace("-", "")
                .substring(0, 12)
                .toLowerCase(Locale.ROOT);
    User user =
        users.save(
            User.create(
                username,
                passwordEncoder.encode(password),
                role,
                "Integration Test",
                null,
                mustChangePassword,
                null));
    em.flush();
    em.clear();
    return user;
  }

  public static final String PASSWORD = "Garden-Lamp-42";

  /** Signs in through the API and returns the access token. */
  protected String tokenFor(User user, String password) throws Exception {
    MvcResult result =
        call(postJson(
                "/api/v1/auth/login",
                json.writeValueAsString(
                    java.util.Map.of("username", user.getUsername(), "password", password))))
            .andReturn();
    if (result.getResponse().getStatus() != 200) {
      throw new IllegalStateException("login failed: " + result.getResponse().getContentAsString());
    }
    return json.readTree(result.getResponse().getContentAsString())
        .get("data")
        .get("accessToken")
        .asText();
  }

  protected String adminToken() throws Exception {
    return tokenFor(createUser(Role.ADMIN, PASSWORD, false), PASSWORD);
  }

  protected static org.springframework.test.web.servlet.request.RequestPostProcessor bearer(
      String token) {
    return request -> {
      request.addHeader("Authorization", "Bearer " + token);
      return request;
    };
  }

  protected String toJson(Object value) throws Exception {
    return json.writeValueAsString(value);
  }

  /** An active employee with a usable login (password {@link #PASSWORD}, no change required). */
  protected com.theroyal.employee.entity.Employee createEmployee() {
    User user = createUser(Role.EMPLOYEE, PASSWORD, false);
    User managed = users.findById(user.getId()).orElseThrow();
    com.theroyal.employee.entity.Employee employee =
        com.theroyal.employee.entity.Employee.create(
            managed,
            "IT-E-" + unique(8),
            new com.theroyal.employee.entity.Employee.Details(
                "Collector " + unique(4),
                "9876543210",
                null,
                null,
                java.time.LocalDate.of(2026, 1, 1),
                null),
            null);
    em.persist(employee);
    em.flush();
    em.clear();
    return employee;
  }

  protected com.theroyal.customer.entity.Customer createCustomer(String name) {
    com.theroyal.customer.entity.Customer customer =
        com.theroyal.customer.entity.Customer.create(
            "IT-C-" + unique(8),
            new com.theroyal.customer.entity.Customer.Details(
                name,
                "9123456780",
                null,
                "12 Market Road",
                "Chowk",
                "Lucknow",
                java.time.LocalDate.of(2026, 1, 1),
                "admin-only note",
                null,
                null),
            null);
    em.persist(customer);
    em.flush();
    em.clear();
    return customer;
  }

  /** Makes {@code employee} the current collector of {@code customer} (directly, no API). */
  protected void assign(
      com.theroyal.employee.entity.Employee employee,
      com.theroyal.customer.entity.Customer customer) {
    em.persist(
        new com.theroyal.assignment.entity.Assignment(
            em.find(com.theroyal.employee.entity.Employee.class, employee.getId()),
            em.find(com.theroyal.customer.entity.Customer.class, customer.getId()),
            java.time.LocalDate.of(2026, 1, 1),
            null,
            "test"));
    em.flush();
    em.clear();
  }

  protected static String unique(int length) {
    return UUID.randomUUID()
        .toString()
        .replace("-", "")
        .substring(0, length)
        .toUpperCase(Locale.ROOT);
  }

  /**
   * Asserts the database refuses a statement, inside a savepoint so the test transaction stays
   * usable. Deferred checks only fire here after {@code SET CONSTRAINTS ALL IMMEDIATE}.
   */
  protected void assertRefused(String message, String sql, Object... args) {
    jdbc.execute("SAVEPOINT refused");
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(sql, args))
        .rootCause()
        .hasMessageContaining(message);
    jdbc.execute("ROLLBACK TO SAVEPOINT refused");
  }

  protected static MockMvcRequestBuildersJson postJson(String path, String body) {
    return new MockMvcRequestBuildersJson(path, body);
  }

  /** Small helper so tests read as {@code call(postJson(path, body).bearer(token))}. */
  protected static final class MockMvcRequestBuildersJson implements RequestBuilder {
    private final org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
        builder;

    private MockMvcRequestBuildersJson(String path, String body) {
      this.builder =
          MockMvcRequestBuilders.post(path).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    public MockMvcRequestBuildersJson bearer(String token) {
      builder.header("Authorization", "Bearer " + token);
      return this;
    }

    @Override
    public org.springframework.mock.web.MockHttpServletRequest buildRequest(
        jakarta.servlet.ServletContext servletContext) {
      return builder.buildRequest(servletContext);
    }
  }
}
