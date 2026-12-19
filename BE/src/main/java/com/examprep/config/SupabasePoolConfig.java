package com.examprep.config;

import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Configuration;

import java.util.regex.Pattern;

/**
 * Aligns HikariCP's pool bounds with Supabase Session Pooler (:5432) limits so load bursts
 * do not trigger EMAXCONNSESSION connection-churn storms, while pre-warming idle connections.
 */
@Slf4j
@Configuration
public class SupabasePoolConfig implements BeanPostProcessor {

    private static final int SUPABASE_SESSION_POOL_SAFE_MAX = 10;
    private static final int SUPABASE_SESSION_POOL_MIN_IDLE = 8;
    private static final Pattern SESSION_POOLER = Pattern.compile(
            "^jdbc:postgresql://(?:[a-z0-9-]+\\.)*pooler\\.supabase\\.com(?::5432)?(?:[/?]|$)",
            Pattern.CASE_INSENSITIVE);

    @Override
    public Object postProcessBeforeInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof HikariDataSource hikari) {
            String url = hikari.getJdbcUrl();
            if (url != null && SESSION_POOLER.matcher(url).find()) {
                // Before initialization Hikari represents an unset maximum with -1.
                if (hikari.getMaximumPoolSize() <= 0 || hikari.getMaximumPoolSize() > SUPABASE_SESSION_POOL_SAFE_MAX) {
                    hikari.setMaximumPoolSize(SUPABASE_SESSION_POOL_SAFE_MAX);
                }
                hikari.setMinimumIdle(Math.min(SUPABASE_SESSION_POOL_MIN_IDLE, hikari.getMaximumPoolSize()));
                log.info("Supabase session pooler detected on :5432; tuned Hikari pool to min={}, max={}",
                        hikari.getMinimumIdle(), hikari.getMaximumPoolSize());
            }
        }
        return bean;
    }
}
