package com.theroyal.auth.repository;

import com.theroyal.auth.entity.LoginAttempt;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LoginAttemptRepository extends JpaRepository<LoginAttempt, Long> {

  List<LoginAttempt> findByUsernameOrderByIdAsc(String username);
}
