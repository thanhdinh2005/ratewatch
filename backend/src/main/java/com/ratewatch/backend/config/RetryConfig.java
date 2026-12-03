package com.ratewatch.backend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires {@link RetryPolicy} as a bean.
 *
 * <p>The policy itself is a plain record with no Spring annotations, so it can
 * be constructed directly in tests ({@code new RetryPolicy(props)}). This class
 * is the only place that connects it to the context — which is also why the
 * scheduler can inject it without the record knowing anything about Spring.
 */
@Configuration(proxyBeanMethods = false)
public class RetryConfig {

  @Bean
  RetryPolicy retryPolicy(RetryProperties properties) {
    return new RetryPolicy(properties);
  }
}
