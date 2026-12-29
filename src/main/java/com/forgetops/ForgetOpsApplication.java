package com.forgetops;

import com.forgetops.common.Http;
import com.forgetops.security.ProductionSafetyCheck;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Day S: Spring Boot's default in-memory user is switched off. ForgetOps authenticates API keys only, and
 * the default user would print a generated password into the log at every start.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class ForgetOpsApplication {

    public static void main(String[] args) {
        Http.hangUpFirst();
        SpringApplication app = new SpringApplication(ForgetOpsApplication.class);
        app.addListeners(new ProductionSafetyCheck.OnStartup());   // Day S: the prod profile refuses dev secrets
        app.run(args);
    }
}
