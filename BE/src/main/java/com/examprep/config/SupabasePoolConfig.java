package com.examprep.config;

import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Configuration;

/**
 * Aligns HikariCP's pool bounds with Supabase Session Pooler (:5432) limits so load bursts
 * do not trigger EMAXCONNSESSION connection-churn storms, while pre-warming idle connections.
 */
@Slf4j
@Configuration
public class SupabasePoolConfig implements BeanPostProcessor {

    private static final int SUPABASE_SESSION_POOL_SAFE_MAX = 10;
    private static final int SUPABASE_SESSION_POOL_MIN_IDLE = 8;

    @Override
    public Object postProcessBeforeInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof HikariDataSource hikari) {
            String url = hikari.getJdbcUrl();
            if (url != null && url.contains("pooler.supabase.com:5432")) {
                if (hikari.getMaximumPoolSize() > SUPABASE_SESSION_POOL_SAFE_MAX) {
                    hikari.setMaximumPoolSize(SUPABASE_SESSION_POOL_SAFE_MAX);
                }
                if (hikari.getMinimumIdle() < SUPABASE_SESSION_POOL_MIN_IDLE) {
                    hikari.setMinimumIdle(SUPABASE_SESSION_POOL_MIN_IDLE);
                }
                if (hikari.getMinimumIdle() > hikari.getMaximumPoolSize()) {
                    hikari.setMinimumIdle(hikari.getMaximumPoolSize());
                }
                log.info("Supabase session pooler detected on :5432; tuned Hikari pool to min={}, max={}",
                        hikari.getMinimumIdle(), hikari.getMaximumPoolSize());
            }
        }
        return bean;
    }
}
