package com.forgetops.security;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.util.ArrayList;
import java.util.List;

/**
 * With the "prod" profile, the app refuses to start on any development shortcut: the dev root token, the
 * dev database password, the dev suppression pepper, the in-memory key vault, no API keys, or the chaos
 * switch. It lists every problem at once, and never prints a value: only which setting is wrong.
 *
 * It runs on the very first startup event, as soon as the configuration is known and before any bean
 * exists: nothing has connected to the database, the vault or Temporal yet when it refuses.
 */
public class ProductionSafetyCheck {

    /** Registered in ForgetOpsApplication.main. */
    public static class OnStartup implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {
        @Override
        public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
            new ProductionSafetyCheck(event.getEnvironment()).check();
        }
    }

    static final String DEV_BAO_TOKEN = "forgetops-dev-root";
    static final String DEV_DB_PASSWORD = "forgetops";
    static final String DEV_PEPPER = "dev-only-suppression-pepper-change-me";

    private final Environment env;

    public ProductionSafetyCheck(Environment env) {
        this.env = env;
    }

    void check() {
        if (!env.acceptsProfiles(Profiles.of("prod"))) {
            return;
        }
        List<String> problems = problems(env);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Refusing to start with the prod profile:\n  - " + String.join("\n  - ", problems));
        }
    }

    static List<String> problems(Environment env) {
        List<String> problems = new ArrayList<>();
        if (!"openbao".equals(env.getProperty("forgetops.keyvault.provider"))) {
            problems.add("forgetops.keyvault.provider must be openbao (the in-memory vault loses every key on restart)");
        }
        if (env.getProperty("forgetops.keyvault.openbao-secret-id", "").length() < 32) {
            problems.add("OPENBAO_SECRET_ID is missing or too short: the app must log in with a role, not carry a token");
        }
        if (!env.getProperty("forgetops.keyvault.openbao-token", "").isBlank()) {
            problems.add("OPENBAO_TOKEN must be empty: a token in the configuration never expires (and the default is public)");
        }
        String dbPassword = env.getProperty("spring.datasource.password", "");
        if (dbPassword.isBlank() || DEV_DB_PASSWORD.equals(dbPassword)) {
            problems.add("spring.datasource.password (DB_PASSWORD) is missing or the dev password");
        }
        String pepper = env.getProperty("forgetops.company.suppression-pepper", "");
        if (DEV_PEPPER.equals(pepper) || pepper.length() < 32) {
            problems.add("FORGETOPS_SUPPRESSION_PEPPER must be a secret of at least 32 characters (not the dev default)");
        }
        String keys = env.getProperty("forgetops.security.api-keys", "");
        if (keys.isBlank()) {
            problems.add("FORGETOPS_API_KEYS is empty");
        }
        String chaos = env.getProperty("forgetops.saga.crash-after-step", "");
        if (!chaos.isBlank()) {
            problems.add("the chaos switch FORGETOPS_CRASH_AFTER_STEP must be off");
        }
        if (!env.getProperty("forgetops.chaos.lying-eraser", "").isBlank()) {
            problems.add("the chaos switch FORGETOPS_CHAOS_LYING_ERASER must be off");
        }
        if (!"false".equalsIgnoreCase(env.getProperty("forgetops.chaos.ghost-vector", "false").trim())) {
            problems.add("the chaos switch FORGETOPS_CHAOS_GHOST_VECTOR must be off");
        }
        if (!"false".equalsIgnoreCase(env.getProperty("forgetops.chaos.stale-model", "false").trim())) {
            problems.add("the chaos switch FORGETOPS_CHAOS_STALE_MODEL must be off");
        }
        if (!"false".equalsIgnoreCase(env.getProperty("forgetops.chaos.relay-crash", "false").trim())) {
            problems.add("the chaos switch FORGETOPS_CHAOS_RELAY_CRASH must be off");
        }
        if (!"false".equalsIgnoreCase(env.getProperty("forgetops.chaos.chatty-traces", "false").trim())) {
            problems.add("the chaos switch FORGETOPS_CHAOS_CHATTY_TRACES must be off");
        }
        if (!"false".equalsIgnoreCase(env.getProperty("forgetops.events.enabled", "false"))
                && !"direct".equals(env.getProperty("forgetops.events.transport"))      // Day 22: no network involved
                && !"SASL_SSL".equals(env.getProperty("forgetops.events.security-protocol"))) {
            problems.add("FORGETOPS_KAFKA_SECURITY must be SASL_SSL (events travel unencrypted and anyone can send some)");
        }
        return problems;
    }
}
