package com.ratewatch.backend.config;

import com.ratewatch.backend.realtime.RealtimeProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * One {@link RestClient} per external system.
 *
 * <p>Built here rather than inside {@code RateApiClient.fetchRate()} because:
 * timeouts are configuration, not code; one instance keeps its configuration
 * in one place for the next client (Supabase, US-06); and US-09 can move the
 * base URL via a property without editing the client class.
 *
 * <p>New to you, worth knowing: Boot auto-configures a {@code RestClient.Builder}
 * bean (prototype-scoped, so mutating it per bean is safe) with the
 * observability hooks already applied. We start from that builder instead of
 * {@code RestClient.builder()}, so tracing/metrics keep working later.
 */
@Configuration(proxyBeanMethods = false)
public class RestClientConfig {

  /**
   * The bean name matters once a second {@code RestClient} exists: injection by
   * type would then be ambiguous. It is not a qualifier yet — just a name.
   */
  @Bean
  RestClient rateApiRestClient(RestClient.Builder builder, RateApiProperties properties) {

    // SimpleClientHttpRequestFactory is the JDK URLConnection implementation:
    // no extra dependency. The Duration setters exist since Spring 6.1, so no
    // manual millis conversion. Note: java.net's URLConnection is fine for one
    // small JSON GET; it is not a connection pool and does not do HTTP/2.
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(properties.connectTimeout());
    requestFactory.setReadTimeout(properties.readTimeout());

    return builder
        .baseUrl(properties.baseUrl())
        .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
        .requestFactory(requestFactory)
        .build();
  }

  /**
   * US-06's client. Second {@link RestClient} in the application, which is why
   * the first bean's name stopped being "just a name": injecting by type is now
   * ambiguous, and both clients must be qualified at the injection point.
   *
   * <p>{@code RealtimeProperties} tolerates an empty URL (it is a String, not a
   * URI), so this bean can be built even when Supabase is not configured. That
   * is intentional: {@code app.realtime.enabled=false} is the supported
   * "no Supabase" mode, and a bean that refuses to start would turn an optional
   * integration into a mandatory one.
   *
   * <p>Timeouts are short on purpose. This call happens after commit, on the
   * scheduler's single thread (US-02), so a hung request delays the next tick
   * rather than a user — but it still delays it. 2 s to connect, 5 s to read
   * covers Supabase's normal latency with room to spare and bounds the worst
   * case at 7 s instead of Lettuce's-style default of "forever".
   */
  @Bean
  RestClient supabaseRestClient(RestClient.Builder builder, RealtimeProperties properties) {

    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(Duration.ofSeconds(2));
    requestFactory.setReadTimeout(Duration.ofSeconds(5));

    RestClient.Builder configured = builder.requestFactory(requestFactory);

    // An absent URL must not produce a client with baseUrl("") — that builds
    // fine and then fails on the first request with an unhelpful URI error.
    // Leaving the base URL unset makes the misconfiguration visible as soon as
    // publish() is attempted, and the enabled flag is the thing that stops
    // publish() from being attempted at all.
    if (properties.url() != null && !properties.url().isBlank()) {
      configured = configured.baseUrl(properties.url());
    }

    return configured.build();
  }
}
