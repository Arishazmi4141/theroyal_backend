package com.theroyal.customer.service;

import com.theroyal.assignment.entity.Assignment;
import com.theroyal.assignment.service.AssignmentService;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.audit.service.Changes;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.numbering.NumberSequenceService;
import com.theroyal.common.text.Mobiles;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.customer.dto.AssignedCustomerResponse;
import com.theroyal.customer.dto.CreateCustomerRequest;
import com.theroyal.customer.dto.CustomerListItem;
import com.theroyal.customer.dto.CustomerResponse;
import com.theroyal.customer.dto.DocumentRequest;
import com.theroyal.customer.dto.DocumentResponse;
import com.theroyal.customer.dto.UpdateCustomerRequest;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.entity.CustomerDocument;
import com.theroyal.customer.entity.CustomerStatus;
import com.theroyal.customer.repository.CustomerDocumentRepository;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.employee.dto.EmployeeBrief;
import com.theroyal.employee.entity.Employee;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.ScopeDeniedException;
import com.theroyal.security.ScopeGuard;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Customer management (CUST-*) and the collector's limited view of assigned customers. */
@Service
public class CustomerService {

  public static final Map<String, String> SORT_FIELDS =
      Map.of(
          "customerRef", "customerRef",
          "fullName", "fullName",
          "city", "city",
          "joiningDate", "joiningDate",
          "createdAt", "createdAt");

  private static final String ENTITY = "CUSTOMER";

  /** List filters (all optional). {@code collectorId} = employee public id. */
  public record Filter(
      String q, CustomerStatus status, String city, String area, UUID collectorId, String mobile) {}

  private final CustomerRepository customers;
  private final CustomerDocumentRepository documents;
  private final AssignmentService assignments;
  private final ScopeGuard scope;
  private final NumberSequenceService numbers;
  private final AuditService audit;
  private final BusinessTime time;

  public CustomerService(
      CustomerRepository customers,
      CustomerDocumentRepository documents,
      AssignmentService assignments,
      ScopeGuard scope,
      NumberSequenceService numbers,
      AuditService audit,
      BusinessTime time) {
    this.customers = customers;
    this.documents = documents;
    this.assignments = assignments;
    this.scope = scope;
    this.numbers = numbers;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ admin reads

  @Transactional(readOnly = true)
  public Page<CustomerListItem> list(Filter f, Pageable pageable) {
    Specification<Customer> spec = search(f.q());
    if (f.status() != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("status"), f.status()));
    }
    String city = Texts.clean(f.city());
    if (city != null) {
      spec =
          spec.and((root, query, cb) ->
              cb.equal(cb.lower(root.get("city")), city.toLowerCase(Locale.ROOT)));
    }
    String area = Texts.clean(f.area());
    if (area != null) {
      spec =
          spec.and((root, query, cb) ->
              cb.equal(cb.lower(root.get("area")), area.toLowerCase(Locale.ROOT)));
    }
    if (f.mobile() != null && !f.mobile().isBlank()) {
      String mobile = Mobiles.normalize(f.mobile(), "mobile", true);
      spec =
          spec.and((root, query, cb) ->
              cb.or(cb.equal(root.get("mobile"), mobile), cb.equal(root.get("altMobile"), mobile)));
    }
    if (f.collectorId() != null) {
      spec = spec.and(currentlyAssignedTo(f.collectorId()));
    }
    Page<Customer> page = customers.findAll(spec, pageable);
    Map<Long, Employee> collectors =
        assignments.currentCollectors(page.getContent().stream().map(Customer::getId).toList());
    return page.map(c ->
        new CustomerListItem(
            c.getPublicId(),
            c.getCustomerRef(),
            c.getFullName(),
            c.getMobile(),
            c.getArea(),
            c.getCity(),
            c.getStatus().name(),
            c.getJoiningDate(),
            c.getPhotoKey() != null,
            EmployeeBrief.of(collectors.get(c.getId()))));
  }

  @Transactional(readOnly = true)
  public CustomerResponse get(UUID publicId) {
    return toResponse(load(publicId));
  }

  @Transactional(readOnly = true)
  public List<DocumentResponse> documents(UUID publicId) {
    Customer customer = load(publicId);
    return documents.findByCustomerIdOrderByIdAsc(customer.getId()).stream()
        .map(DocumentResponse::of)
        .toList();
  }

  // ------------------------------------------------------------------ admin writes

  @Transactional
  public CustomerResponse create(
      CreateCustomerRequest r, AuthenticatedUser actor, ClientInfo client) {
    LocalDate joining = r.joiningDate() == null ? time.today() : r.joiningDate();
    Customer.Details details =
        details(
            r.fullName(),
            r.mobile(),
            r.altMobile(),
            r.address(),
            r.area(),
            r.city(),
            joining,
            r.notes(),
            r.nomineeName(),
            r.nomineeMobile());
    Employee collector =
        r.collectorId() == null ? null : assignments.activeEmployee(r.collectorId(), "collectorId");
    Customer customer =
        customers.save(
            Customer.create(numbers.next(NumberSequenceService.CUSTOMER), details, actor.userId()));
    audit.record(
        AuditEntry.of(AuditAction.CUSTOMER_CREATED)
            .actor(actor.userId(), actor.role())
            .entity(ENTITY, customer.getPublicId().toString())
            .after(customer.snapshot())
            .client(client)
            .build());
    if (r.document() != null) {
      addDocument(customer, r.document(), actor, client);
    }
    if (collector != null) {
      assignments.change(customer, collector, "Assigned at registration", actor.userId(), client);
    }
    return toResponse(customer);
  }

  @Transactional
  public CustomerResponse update(
      UUID publicId, UpdateCustomerRequest r, AuthenticatedUser actor, ClientInfo client) {
    Customer customer = loadForUpdate(publicId);
    if (r.version() != customer.getVersion()) {
      throw new ConflictException(
          "VERSION_CONFLICT", "This record was changed by someone else. Reload and try again.");
    }
    Map<String, Object> before = customer.snapshot();
    customer.update(
        details(
            r.fullName(),
            r.mobile(),
            r.altMobile(),
            r.address(),
            r.area(),
            r.city(),
            r.joiningDate(),
            r.notes(),
            r.nomineeName(),
            r.nomineeMobile()),
        actor.userId());
    Changes changes = Changes.between(before, customer.snapshot());
    if (!changes.isEmpty()) {
      audit.record(
          AuditEntry.of(AuditAction.CUSTOMER_UPDATED)
              .actor(actor.userId(), actor.role())
              .entity(ENTITY, customer.getPublicId().toString())
              .before(changes.before())
              .after(changes.after())
              .client(client)
              .build());
    }
    customers.flush();
    return toResponse(customer);
  }

  /**
   * ACTIVE ↔ INACTIVE. Customers are never deleted. A customer with an active loan cannot be
   * deactivated ({@code 422 CUSTOMER_HAS_ACTIVE_LOAN}).
   */
  @Transactional
  public CustomerResponse setActive(
      UUID publicId, boolean active, AuthenticatedUser actor, ClientInfo client) {
    Customer customer = loadForUpdate(publicId);
    CustomerStatus target = active ? CustomerStatus.ACTIVE : CustomerStatus.INACTIVE;
    if (!active && customers.hasActiveLoan(customer.getId())) {
      throw new BusinessRuleException(
          "CUSTOMER_HAS_ACTIVE_LOAN",
          "This customer has an active loan. Close or settle it before deactivating.");
    }
    if (customer.getStatus() != target) {
      CustomerStatus previous = customer.getStatus();
      customer.changeStatus(target, actor.userId());
      audit.record(
          AuditEntry.of(active ? AuditAction.CUSTOMER_ACTIVATED : AuditAction.CUSTOMER_DEACTIVATED)
              .actor(actor.userId(), actor.role())
              .entity(ENTITY, customer.getPublicId().toString())
              .before(Map.of("status", previous.name()))
              .after(Map.of("status", target.name()))
              .client(client)
              .build());
      customers.flush();
    }
    return toResponse(customer);
  }

  @Transactional
  public DocumentResponse addDocument(
      UUID publicId, DocumentRequest r, AuthenticatedUser actor, ClientInfo client) {
    return addDocument(loadForUpdate(publicId), r, actor, client);
  }

  // ------------------------------------------------------------------ collector ("me") views

  @Transactional(readOnly = true)
  public Page<AssignedCustomerResponse> assignedTo(
      AuthenticatedUser me, String q, Pageable pageable) {
    Optional<Long> employeeId = scope.employeeIdOf(me);
    if (employeeId.isEmpty()) {
      return Page.empty(pageable);
    }
    Specification<Customer> spec = search(q).and(currentlyAssignedToEmployeeId(employeeId.get()));
    return customers.findAll(spec, pageable).map(AssignedCustomerResponse::of);
  }

  /** 404 (and an ACCESS_DENIED_SCOPE audit row) unless the customer is assigned to the caller. */
  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public AssignedCustomerResponse assignedCustomer(
      AuthenticatedUser me, UUID publicId, ClientInfo client) {
    return AssignedCustomerResponse.of(scope.requireAssignedCustomer(me, publicId, client));
  }

  // ------------------------------------------------------------------ helpers

  private DocumentResponse addDocument(
      Customer customer, DocumentRequest r, AuthenticatedUser actor, ClientInfo client) {
    CustomerDocument document =
        documents.save(
            CustomerDocument.create(customer.getId(), r.docType(), r.lastFour(), actor.userId()));
    audit.record(
        AuditEntry.of(AuditAction.CUSTOMER_DOCUMENT_ADDED)
            .actor(actor.userId(), actor.role())
            .entity(ENTITY, customer.getPublicId().toString())
            .after(
                Map.of(
                    "docType",
                    document.getDocType().name(),
                    "maskedNumber",
                    document.getMaskedNumber()))
            .client(client)
            .build());
    documents.flush();
    return DocumentResponse.of(document);
  }

  /** Name (contains), reference (contains) or mobile (starts with); wildcards are escaped. */
  private static Specification<Customer> search(String q) {
    String term = Texts.clean(q);
    if (term == null) {
      return (root, query, cb) -> cb.conjunction();
    }
    String lower = term.toLowerCase(Locale.ROOT);
    String like = Texts.likeContains(lower);
    String digits = term.replaceAll("[\\s\\-+]", "");
    return (root, query, cb) -> {
      var name = cb.like(cb.lower(root.get("fullName")), like, '\\');
      var ref = cb.like(cb.lower(root.get("customerRef")), like, '\\');
      if (digits.matches("\\d{3,}")) {
        String prefix = Texts.likeContains(digits).substring(1);
        return cb.or(
            name,
            ref,
            cb.like(root.get("mobile"), prefix, '\\'),
            cb.like(root.get("altMobile"), prefix, '\\'));
      }
      return cb.or(name, ref);
    };
  }

  private static Specification<Customer> currentlyAssignedTo(UUID employeePublicId) {
    return (root, query, cb) -> {
      Subquery<Long> sub = query.subquery(Long.class);
      Root<Assignment> a = sub.from(Assignment.class);
      sub.select(a.get("id"))
          .where(
              cb.equal(a.get("customer"), root),
              cb.isNull(a.get("validTo")),
              cb.equal(a.get("employee").get("publicId"), employeePublicId));
      return cb.exists(sub);
    };
  }

  private static Specification<Customer> currentlyAssignedToEmployeeId(Long employeeId) {
    return (root, query, cb) -> {
      Subquery<Long> sub = query.subquery(Long.class);
      Root<Assignment> a = sub.from(Assignment.class);
      sub.select(a.get("id"))
          .where(
              cb.equal(a.get("customer"), root),
              cb.isNull(a.get("validTo")),
              cb.equal(a.get("employee").get("id"), employeeId));
      return cb.exists(sub);
    };
  }

  private Customer load(UUID publicId) {
    return customers.findByPublicId(publicId).orElseThrow(() -> new NotFoundException("Customer"));
  }

  private Customer loadForUpdate(UUID publicId) {
    return customers
        .findByPublicIdForUpdate(publicId)
        .orElseThrow(() -> new NotFoundException("Customer"));
  }

  private Customer.Details details(
      String fullName,
      String mobile,
      String altMobile,
      String address,
      String area,
      String city,
      LocalDate joiningDate,
      String notes,
      String nomineeName,
      String nomineeMobile) {
    String name = Texts.clean(fullName);
    if (name == null) {
      throw ValidationFailedException.of("fullName", "is required");
    }
    String cleanAddress = Texts.clean(address);
    if (cleanAddress == null) {
      throw ValidationFailedException.of("address", "is required");
    }
    String cleanCity = Texts.clean(city);
    if (cleanCity == null) {
      throw ValidationFailedException.of("city", "is required");
    }
    if (joiningDate.isAfter(time.today())) {
      throw ValidationFailedException.of("joiningDate", "cannot be in the future");
    }
    return new Customer.Details(
        name,
        Mobiles.normalize(mobile, "mobile", true),
        Mobiles.normalize(altMobile, "altMobile", false),
        cleanAddress,
        Texts.clean(area),
        cleanCity,
        joiningDate,
        Texts.cleanMultiline(notes),
        Texts.clean(nomineeName),
        Mobiles.normalize(nomineeMobile, "nomineeMobile", false));
  }

  private CustomerResponse toResponse(Customer c) {
    Employee collector = assignments.currentCollectors(List.of(c.getId())).get(c.getId());
    return new CustomerResponse(
        c.getPublicId(),
        c.getCustomerRef(),
        c.getFullName(),
        c.getMobile(),
        c.getAltMobile(),
        c.getAddress(),
        c.getArea(),
        c.getCity(),
        c.getJoiningDate(),
        c.getNotes(),
        c.getStatus().name(),
        c.getPhotoKey() != null,
        c.getNomineeName(),
        c.getNomineeMobile(),
        c.getNomineeIdPhotoKey() != null,
        EmployeeBrief.of(collector),
        c.getCreatedAt(),
        c.getVersion());
  }
}
