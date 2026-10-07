package com.kodicia.billing.postgres;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.Tag;
import org.springframework.test.context.ContextConfiguration;

/**
 * Marks a test class as part of the {@code postgres} group: excluded from the default run, and its Spring context
 * uses the real PostgreSQL container instead of H2. Put it on a subclass of an existing H2 test to run the SAME
 * assertions on PostgreSQL.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@Tag("postgres")
@ContextConfiguration(initializers = PostgresSupport.Initializer.class)
public @interface PostgresTest {
}
