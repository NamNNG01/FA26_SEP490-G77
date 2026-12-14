package com.examprep.support;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Applies the complete Flyway migration chain against a real embedded PostgreSQL 14 instance
 * and boots Hibernate with {@code ddl-auto=validate} to catch any drift between JPA entities
 * and PostgreSQL migrations before deployment.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
                "spring.jpa.hibernate.ddl-auto=validate",
                "spring.flyway.enabled=true",
                "spring.flyway.locations=classpath:db/migration",
                "spring.flyway.baseline-on-migrate=false"
        }
)
@ActiveProfiles("test")
class FlywayPostgresSchemaValidationTest {

    private static EmbeddedPostgres pg;

    @DynamicPropertySource
    static void registerPostgres(DynamicPropertyRegistry registry) throws IOException {
        pg = EmbeddedPostgres.start();
        registry.add("spring.datasource.url", () -> pg.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "postgres");
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @AfterAll
    static void shutdownPostgres() throws IOException {
        if (pg != null) {
            pg.close();
        }
    }

    @Autowired
    private Flyway flyway;

    @Test
    void allFlywayMigrationsApplyAndPassHibernateValidate() {
        var info = flyway.info();
        assertNotNull(info.current(), "Flyway should have applied at least one migration");
        assertEquals(0, info.pending().length, "All Flyway migrations should be applied cleanly");
    }
}
