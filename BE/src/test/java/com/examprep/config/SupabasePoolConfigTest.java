package com.examprep.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SupabasePoolConfigTest {
    private final SupabasePoolConfig config = new SupabasePoolConfig();

    @ParameterizedTest
    @ValueSource(strings = {":5432/postgres?sslmode=require", "/postgres"})
    void capsSessionPoolsAndWarmsIdleConnections(String suffix) {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setJdbcUrl("jdbc:postgresql://aws-0-ap-southeast-1.pooler.supabase.com" + suffix);
            pool.setMaximumPoolSize(35);
            pool.setMinimumIdle(5);
            config.postProcessBeforeInitialization(pool, "dataSource");
            assertEquals(10, pool.getMaximumPoolSize());
            assertEquals(8, pool.getMinimumIdle());
            pool.setMaximumPoolSize(4);
            config.postProcessBeforeInitialization(pool, "dataSource");
            assertEquals(4, pool.getMaximumPoolSize());
            assertEquals(4, pool.getMinimumIdle());
        }
    }

    @Test
    void handlesUnsetHikariDefaults() {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setJdbcUrl("jdbc:postgresql://aws-0-us-east-1.pooler.supabase.com:5432/postgres");
            config.postProcessBeforeInitialization(pool, "dataSource");
            assertEquals(10, pool.getMaximumPoolSize());
            assertEquals(8, pool.getMinimumIdle());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost:5432", "aws-0-us-east-1.pooler.supabase.com:6543"})
    void leavesOtherPoolsAlone(String host) {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setJdbcUrl("jdbc:postgresql://" + host + "/postgres");
            pool.setMaximumPoolSize(35);
            pool.setMinimumIdle(5);
            config.postProcessBeforeInitialization(pool, "dataSource");
            assertEquals(35, pool.getMaximumPoolSize());
            assertEquals(5, pool.getMinimumIdle());
        }
    }
}
