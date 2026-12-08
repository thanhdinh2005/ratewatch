package com.ratewatch.backend.config;

import com.ratewatch.backend.cache.LatestRate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one Redis template US-05 needs.
 *
 * <p>Why a dedicated bean instead of Boot's auto-configured
 * {@code RedisTemplate<Object, Object>}: that one defaults to JDK
 * serialization, so every cached value becomes an opaque
 * {@code \xac\xed...} blob in {@code redis-cli} and is tied to the exact
 * class version that wrote it. A deploy that changes {@code LatestRate}
 * would then fail to deserialize old entries — and because Redis has no
 * persistence here, the only symptom is a cache miss you cannot see.
 * JSON keeps the stored value inspectable and the failure mode obvious.
 *
 * <p>Boot's auto-configured template stays untouched: it is registered under
 * the name {@code redisTemplate}, so this bean name must differ or the
 * auto-configuration backs off and the generic template disappears for
 * everyone else. Different name, different type — no conflict either way.
 *
 * <p>New to you: {@link JacksonJsonRedisSerializer} is the Jackson <b>3</b>
 * serializer ({@code tools.jackson}), which is what Boot 4.2 brings.
 * {@code Jackson2JsonRedisSerializer} still exists in the same package and
 * compiles against a different ObjectMapper type; using it here would drag
 * the older Jackson onto the classpath for no reason.
 *
 * <p>The {@link JsonMapper} is injected rather than built: Boot's instance
 * already has the application's Jackson customizations applied, so the cache
 * and the REST layer serialize {@code Instant} and {@code BigDecimal} the
 * same way.
 */
@Configuration(proxyBeanMethods = false)
public class RedisConfig {

  @Bean
  RedisTemplate<String, LatestRate> latestRateRedisTemplate(
      RedisConnectionFactory connectionFactory,
      JsonMapper jsonMapper) {

    // Keys are Strings, not JDK-serialized objects: `GET rate:latest` has to
    // work from redis-cli and from the runbook, which is half of what makes
    // a cache debuggable at 2am.
    StringRedisSerializer keySerializer = new StringRedisSerializer();

    // Typed, not generic-with-type-info: the key already has exactly one
    // value type, so embedding class names in the payload would be noise.
    JacksonJsonRedisSerializer<LatestRate> valueSerializer =
        new JacksonJsonRedisSerializer<>(jsonMapper, LatestRate.class);

    RedisTemplate<String, LatestRate> template = new RedisTemplate<>();
    template.setConnectionFactory(connectionFactory);
    template.setKeySerializer(keySerializer);
    template.setHashKeySerializer(keySerializer);
    template.setValueSerializer(valueSerializer);
    template.setHashValueSerializer(valueSerializer);
    return template;
  }
}
