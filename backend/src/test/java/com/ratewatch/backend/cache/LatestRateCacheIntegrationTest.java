package com.ratewatch.backend.cache;

import com.ratewatch.backend.TestcontainersConfiguration;
import com.ratewatch.backend.entity.RateHistory;
import com.ratewatch.backend.repository.RateHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * US-05 against a real Redis and a real Postgres.
 *
 * <p>Why this exists next to {@code LatestRateCacheTest}: the unit test stubs
 * {@code ValueOperations}, so it can prove <em>which calls</em> happen but not
 * that Redis accepts them. Two things are only true against a server:
 *
 * <ol>
 *   <li><b>The serializer round-trips.</b> {@code LatestRate} contains
 *       {@link Instant} and {@link BigDecimal}; a misconfigured serializer
 *       fails at deserialize time, in production, on a cache hit — the one
 *       path no unit test can reach.</li>
 *   <li><b>The TTL is actually written.</b> {@code set(key, value, ttl)} can
 *       be stubbed; only {@code TTL} from the server proves an expiry exists.</li>
 * </ol>
 *
 * <p>Setup notes:
 * <ul>
 *   <li>Redis is a plain {@link GenericContainer}, wired by hand through
 *       {@link DynamicPropertySource} rather than {@code @ServiceConnection}:
 *       Boot's Redis connection-details factory only recognises
 *       {@code com.redis.testcontainers.RedisContainer}, which would mean an
 *       extra dependency for no learning value. Postgres still uses
 *       {@code @ServiceConnection} through the shared configuration.</li>
 *   <li>The cache key is overridden so these tests cannot collide with a
 *       developer's real {@code rate:latest} entry.</li>
 *   <li>No {@code @Transactional}: the point is to observe what a real commit
 *       and a real Redis write leave behind, and a rollback would hide both.</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class LatestRateCacheIntegrationTest {

  private static final String KEY = "test:rate:latest";

  /**
   * Not one hour on purpose: see the note in {@code LatestRateCacheTest}.
   * A TTL that equals a plausible hardcoded constant lets a hardcoded TTL
   * pass. The assertion below compares against this value, so the value has
   * to be one the implementation could not have guessed.
   */
  private static final Duration TTL = Duration.ofMinutes(37);

  private static final Instant FETCHED_AT = Instant.parse("2026-12-06T00:17:02Z");

  private static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
          .withExposedPorts(6379);

  static {
    REDIS.start();
  }

  @DynamicPropertySource
  static void redisProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.data.redis.host", REDIS::getHost);
    registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    registry.add("app.cache.key", () -> KEY);
    registry.add("app.cache.ttl", TTL::toString);
  }

  @Autowired
  private LatestRateCache latestRateCache;

  @Autowired
  private RedisTemplate<String, LatestRate> latestRateRedisTemplate;

  @Autowired
  private RateHistoryRepository rateHistoryRepository;

  @BeforeEach
  void reset() {
    // Redis has no persistence in this stack and the table is shared with
    // other @SpringBootTest classes, so each test starts from a known state
    // instead of inheriting whatever the previous one committed.
    latestRateRedisTemplate.delete(KEY);
    rateHistoryRepository.deleteAll();
  }

  // ------------------------------------------------------------------ helpers

  private static LatestRate latestRate() {
    return new LatestRate(
        new BigDecimal("25779.2061"),
        new BigDecimal("28293.5399"),
        FETCHED_AT,
        FETCHED_AT.plus(Duration.ofDays(1)));
  }

  private static RateHistory persistedRow() {
    return RateHistory.create(
        new BigDecimal("25779.206142"),
        new BigDecimal("0.911134"),
        FETCHED_AT,
        FETCHED_AT.plus(Duration.ofDays(1)));
  }

  private long ttlSeconds() {
    Long ttl = latestRateRedisTemplate.getExpire(KEY, TimeUnit.SECONDS);
    return ttl == null ? -2 : ttl;
  }

  // -------------------------------------------------------------------- tests

  /**
   * The serializer is the only piece of US-05 that a mock cannot verify.
   * {@code Instant} and {@code BigDecimal} are the two fields that break most
   * often: without a JavaTime-aware mapper, an Instant round-trips as a
   * number or throws, and BigDecimal can come back as a Double.
   */
  @Test
  void roundTripsTheValueThroughTheRealSerializer() {
    latestRateRedisTemplate.opsForValue().set(KEY, latestRate());

    LatestRate readBack = latestRateRedisTemplate.opsForValue().get(KEY);

    assertThat(readBack).isNotNull();
    // isEqualByComparingTo, not isEqualTo: BigDecimal.equals is scale-sensitive
    // and the scale is an implementation detail of the serializer.
    assertThat(readBack.usdToVnd()).isEqualByComparingTo("25779.2061");
    assertThat(readBack.eurToVnd()).isEqualByComparingTo("28293.5399");
    assertThat(readBack.fetchedAt()).isEqualTo(FETCHED_AT);
    assertThat(readBack.nextUpdateAt()).isEqualTo(FETCHED_AT.plus(Duration.ofDays(1)));
  }

  /**
   * A miss must leave a real, expiring entry behind — not just "return the
   * right value". A cache that never writes is invisible in every assertion
   * that only checks the returned object.
   */
  @Test
  void fillsTheCacheOnAMissAndGivesTheEntryATtl() {
    rateHistoryRepository.saveAndFlush(persistedRow());

    Optional<LatestRate> result = latestRateCache.getLatest();

    assertThat(result).hasValueSatisfying(rate ->
        assertThat(rate.fetchedAt()).isEqualTo(FETCHED_AT));

    // -2 means "no such key", -1 means "key without expiry". Both would pass a
    // naive "the cache has the value" check and both are wrong.
    // The upper bound is TTL itself, minus a few seconds of clock/round-trip
    // slack — not "any positive number", which a hardcoded 1h would satisfy.
    assertThat(ttlSeconds())
        .as("the fill must carry the CONFIGURED ttl (%s), not a hardcoded one", TTL)
        .isBetween(TTL.toSeconds() - 5, TTL.toSeconds());
  }

  /**
   * The real proof that the read path prefers Redis: Postgres does not have
   * the row at all, yet the answer is complete. If the implementation queried
   * Postgres first, or fell through to it on a hit, this would return empty.
   */
  @Test
  void servesFromRedisWhenPostgresHasNothing() {
    latestRateRedisTemplate.opsForValue().set(KEY, latestRate());
    assertThat(rateHistoryRepository.count()).isZero();

    Optional<LatestRate> result = latestRateCache.getLatest();

    assertThat(result)
        .as("a warm cache must answer without Postgres")
        .hasValueSatisfying(rate ->
            assertThat(rate.fetchedAt()).isEqualTo(FETCHED_AT));
  }

  /**
   * The design rationale of {@code RedisConfig}, asserted: the stored bytes
   * are JSON, so {@code redis-cli GET rate:latest} is readable during an
   * incident. JDK serialization would make this test fail with binary noise.
   */
  @Test
  void storesTheValueAsInspectableJson() {
    latestRateRedisTemplate.opsForValue().set(KEY, latestRate());

    byte[] raw;
    try (RedisConnection connection =
             latestRateRedisTemplate.getConnectionFactory().getConnection()) {
      raw = connection.stringCommands().get(KEY.getBytes(StandardCharsets.UTF_8));
    }

    assertThat(raw).isNotNull();
    String json = new String(raw, StandardCharsets.UTF_8);
    assertThat(json)
        .as("the payload must be readable in redis-cli, not an opaque JDK blob")
        .contains("fetchedAt")
        .contains("2026-12-06T00:17:02Z");
  }
}
