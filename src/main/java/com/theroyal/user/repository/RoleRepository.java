package com.theroyal.user.repository;

import com.theroyal.user.entity.Role;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoleRepository extends JpaRepository<Role, Long> {

  Optional<Role> findByCode(String code);

  @Query(
      value =
          """
          SELECT p.code FROM permissions p
          JOIN role_permissions rp ON rp.permission_id = p.id
          WHERE rp.role_id = :roleId
          ORDER BY p.code
          """,
      nativeQuery = true)
  List<String> findPermissionCodes(@Param("roleId") long roleId);
}
