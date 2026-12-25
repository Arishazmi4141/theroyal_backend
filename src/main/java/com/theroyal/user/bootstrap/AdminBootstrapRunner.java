package com.theroyal.user.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Runs {@link AdminBootstrapService} at startup when APP_BOOTSTRAP_ADMIN_* are set. */
@Component
public class AdminBootstrapRunner implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

  private final BootstrapAdminProperties properties;
  private final AdminBootstrapService service;

  public AdminBootstrapRunner(BootstrapAdminProperties properties, AdminBootstrapService service) {
    this.properties = properties;
    this.service = service;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!properties.isConfigured()) {
      return;
    }
    service
        .createIfNoAdmin(properties.username(), properties.password(), properties.fullName())
        .ifPresentOrElse(
            username ->
                log.info(
                    "First administrator '{}' created; the password must be changed at the first"
                        + " sign-in. Remove APP_BOOTSTRAP_ADMIN_* now.",
                    username),
            () ->
                log.info(
                    "APP_BOOTSTRAP_ADMIN_* is set but an administrator already exists; nothing"
                        + " created. Remove these variables."));
  }
}
