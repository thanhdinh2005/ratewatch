package com.ratewatch.backend.realtime;

import com.ratewatch.backend.cache.LatestRate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * The contract of US-06's write side, asserted against a real
 * {@link RestClient} talking to a mock HTTP server — no Supabase project, no
 * Docker.
 *
 * <p>Why this is the right tool here: there is no local Supabase (scope says
 * Cloud free tier only), so the alternative is either no test or a manual
 * curl. {@code MockRestServiceServer} exercises the parts that actually break
 * in production — the URL path, the two auth headers, the conflict-resolution
 * header, the JSON body shape — without a network.
 *
 * <p>The mock server is bound to the builder, so the {@link RestClient} under
 * test is a real one. A hand-built client with a stubbed request factory would
 * prove nothing about the serializer or the header set.
 *
 * <p><b>Assumption:</b> {@code publish()} takes a fully built URL from the
 * client's {@code baseUrl} plus a path segment. If you choose to build the
 * absolute URL yourself instead, update {@code requestTo} below — the assertion
 * is about the final URL, not about how it was assembled.
 */
class RateTickPublisherTest {

  private static final String BASE_URL = "https://demo.supabase.co";
  private static final String SERVICE_KEY = "service-role-key-for-tests";
  private static final String TABLE = "rate_tick";
  private static final String EXPECTED_URL = BASE_URL + "/rest/v1/" + TABLE;

  private static final Instant FETCHED_AT = Instant.parse("2026-12-08T00:02:31Z");
  private static final Instant NOW = Instant.parse("2026-12-08T01:00:00Z");

  private MockRestServiceServer server;
  private RateTickPublisher publisher;

  @BeforeEach
  void setUp() {
    // RestClient.builder() directly, not Boot's builder: this is a plain unit
    // test with no Spring context, and the production bean's configuration is
    // asserted separately by having the same base URL here.
    RestClient.Builder builder = RestClient.builder()
        .baseUrl(BASE_URL)
        .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);

    server = MockRestServiceServer.bindTo(builder).build();

    publisher = new RateTickPublisher(
        builder.build(),
        new RealtimeProperties(true, BASE_URL, SERVICE_KEY, TABLE));
  }

  // ------------------------------------------------------------------ helpers

  private static LatestRate rate() {
    return new LatestRate(
        new BigDecimal("26002.5260"),
        new BigDecimal("28254.5247"),
        FETCHED_AT,
        FETCHED_AT.plus(Duration.ofHours(24)));
  }

  /** The URL the implementation is expected to POST to. */
  private void expectPostTo(String url, HttpStatus status) {
    server.expect(requestTo(url))
        .andExpect(method(HttpMethod.POST))
        .andRespond(status == HttpStatus.CREATED
            ? withSuccess("", MediaType.APPLICATION_JSON)
            : withStatus(status));
  }

  // -------------------------------------------------------------------- tests

  /**
   * The happy path, and the one assertion that encodes "must not accumulate":
   * the request must ask the server to MERGE on conflict. A plain INSERT would
   * be accepted by Supabase and would grow a second history table, which the
   * scope explicitly forbids. The failure mode is silent, so it needs a test.
   */
  @Test
  void upsertsASingleRowRatherThanInserting() {
    server.expect(requestTo(EXPECTED_URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Prefer", containsString("resolution=merge-duplicates")))
        .andRespond(withSuccess("", MediaType.APPLICATION_JSON));

    publisher.publish(rate(), NOW);

    server.verify();
  }

  /**
   * Supabase needs the key twice in two different headers, checked by two
   * different layers: the API gateway reads {@code apikey}, the database layer
   * reads the bearer token. Sending only one is a 401 whose message does not
   * say which one is missing.
   */
  @Test
  void sendsTheServiceKeyInBothHeaders() {
    server.expect(requestTo(EXPECTED_URL))
        .andExpect(header("apikey", SERVICE_KEY))
        .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + SERVICE_KEY))
        .andRespond(withSuccess("", MediaType.APPLICATION_JSON));

    publisher.publish(rate(), NOW);

    server.verify();
  }

  /**
   * The body must carry the fixed row id, snake_case field names matching the
   * table, and both timestamps. {@code fetchedAt} and {@code updatedAt} are
   * deliberately different values so a swapped pair cannot pass.
   */
  @Test
  void sendsTheRowShapeTheTableExpects() {
    server.expect(requestTo(EXPECTED_URL))
        .andExpect(jsonPath("$.id").value(RateTick.LATEST_ROW_ID))
        .andExpect(jsonPath("$.usd_to_vnd").value(26002.5260))
        .andExpect(jsonPath("$.eur_to_vnd").value(28254.5247))
        .andExpect(jsonPath("$.fetched_at").value("2026-12-08T00:02:31Z"))
        .andExpect(jsonPath("$.updated_at").value("2026-12-08T01:00:00Z"))
        .andRespond(withSuccess("", MediaType.APPLICATION_JSON));

    publisher.publish(rate(), NOW);

    server.verify();
  }

  /**
   * Invariant from AGENTS.md §4: Supabase being unreachable must not fail the
   * sync. {@code publish()} is called from an AFTER_COMMIT listener, where an
   * exception cannot roll anything back — it can only turn a successful fetch
   * into a failed tick.
   */
  @Test
  void doesNotThrowWhenSupabaseReturnsAServerError() {
    expectPostTo(EXPECTED_URL, HttpStatus.SERVICE_UNAVAILABLE);

    assertThatCode(() -> publisher.publish(rate(), NOW)).doesNotThrowAnyException();
  }

  /**
   * A 401 is a configuration bug (wrong key, or {@code anon} instead of
   * {@code service_role}), not a transient outage. It still must not escape —
   * but this test exists so the two are distinguishable in logs later.
   */
  @Test
  void doesNotThrowOnAnAuthFailureEither() {
    expectPostTo(EXPECTED_URL, HttpStatus.UNAUTHORIZED);

    assertThatCode(() -> publisher.publish(rate(), NOW)).doesNotThrowAnyException();
  }

  /*
   * Deliberately absent: a test for HttpMessageConversionException.
   *
   * With return=minimal + toBodilessEntity() the response body is never parsed,
   * so that exception is unreachable today — and a test that cannot trigger the
   * exception it names is worse than no test, because it looks like coverage.
   *
   * The risk is recorded in the production catch instead: RateTickPublisher
   * catches RestClientException (the widest type this call can throw), which
   * covers HttpMessageConversionException if return=representation is ever
   * switched on. If you make that switch, add the test here — a mock returning
   * text/html with 200 status is the case to simulate.
   */

  /**
   * The disabled path must be a true no-op: not "send and ignore".
   *
   * <p><b>This test was wrong once, and that is worth keeping in the code.</b>
   * The first version built the disabled publisher with its OWN {@code
   * RestClient.builder()} while the mock server was bound to the {@code
   * builder} in {@code setUp()} — a different instance. Requests from the
   * disabled publisher therefore went to a client the mock had never seen, so
   * they passed silently and {@code server.verify()} asserted on a server that
   * could not observe them. The test was green while {@code publish()} ignored
   * the flag entirely.
   *
   * <p>The fix is to share the bound builder, which the assertion below proves:
   * with zero expectations registered, any request is an
   * {@code AssertionError} from the mock, not a no-op.
   */
  @Test
  void sendsNothingAtAllWhenDisabled() {
    RestClient.Builder boundBuilder = RestClient.builder().baseUrl(BASE_URL);
    MockRestServiceServer disabledServer = MockRestServiceServer.bindTo(boundBuilder).build();

    RateTickPublisher disabled = new RateTickPublisher(
        boundBuilder.build(),
        new RealtimeProperties(false, BASE_URL, SERVICE_KEY, TABLE));

    assertThatCode(() -> disabled.publish(rate(), NOW)).doesNotThrowAnyException();

    // Zero expectations were registered. verify() passing means nothing was
    // consumed; an actual request would have failed before reaching here.
    disabledServer.verify();
  }

  /**
   * Guard against the URL being built without a separator — verified during
   * spike: {@code uri("rate_tick")} does NOT append to the base path and
   * produces a wrong URL, silently. This asserts the single-slash form.
   *
   * <p>Uses a deliberately different base URL so the assertion cannot pass
   * because of a coincidence with BASE_URL.
   */
  @Test
  void joinsTheTableNameOntoTheRestV1PathNotTheHost() {
    RestClient.Builder builder = RestClient.builder().baseUrl("https://other.supabase.co");
    MockRestServiceServer otherServer = MockRestServiceServer.bindTo(builder).build();

    otherServer.expect(requestTo("https://other.supabase.co/rest/v1/rate_tick"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(withSuccess("", MediaType.APPLICATION_JSON));

    new RateTickPublisher(builder.build(),
        new RealtimeProperties(true, "https://other.supabase.co", SERVICE_KEY, TABLE))
        .publish(rate(), NOW);

    otherServer.verify();
  }
}
