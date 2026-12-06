package com.manish.consistency;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import com.manish.consistency.client.FakeLlmClient;
import com.manish.consistency.config.CleanMigrateFlywayConfig;
import com.manish.consistency.config.FakeLlmConfig;
import com.manish.consistency.service.storage.TempStorageDirectoryInitializer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

/**
 * Full application context against the local {@code consistency_test} schema, rebuilt from empty by Flyway,
 * with uploaded files in a temporary directory, a {@link FakeLlmClient} instead of the real LLM client (default
 * reply: no facts) and MockMvc available. All integration tests share this one
 * configuration, so the context (and the schema clean) happens once per run.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({ CleanMigrateFlywayConfig.class, FakeLlmConfig.class })
@ContextConfiguration(initializers = TempStorageDirectoryInitializer.class)
public @interface IntegrationTest {
}
