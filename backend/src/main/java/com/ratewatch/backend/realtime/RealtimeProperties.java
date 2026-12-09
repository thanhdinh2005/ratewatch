package com.ratewatch.backend.realtime;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Binds {@code app.realtime.*} — the Supabase trigger row (US-06).
 *
 * <p>Read this as "how to reach one table over PostgREST", not "Supabase
 * configuration": the backend never talks to Supabase's database directly and
 * never reads from it. Postgres (US-04) stays the source of truth; this row is
 * only a notification for the live dashboard.
 *
 * <h2>Why {@code enabled} is not optional here</h2>
 *
 * <p>With {@code app.api.base-url} (US-01), a missing value fails at startup
 * because it binds to a {@link java.net.URI}. A {@code String} URL does not:
 * an empty base URL builds fine and only fails on the first request — verified,
 * {@code RestClient.builder().baseUrl("")} throws nothing. Without a flag,
 * every test run and every laptop session would send real requests to a
 * Supabase project, or fail trying. So the flag is the only thing standing
 * between "tests" and "the internet".
 *
 * <p>{@code serviceKey} is the <b>service_role</b> key, never the {@code anon}
 * key: row-level security blocks anonymous inserts, and the resulting failure
 * is a 401 that looks like an auth bug rather than a key-choice bug.
 *
 * <p>The key is a secret. It must arrive through the environment
 * ({@code SUPABASE_SERVICE_KEY}) and must never be committed or logged.
 *
 * @param enabled    master switch; {@code false} means publish() is a no-op
 * @param url        project base URL WITHOUT a trailing slash, e.g.
 *                   {@code https://xyzcompany.supabase.co}
 * @param serviceKey service_role JWT; sent as both {@code apikey} and
 *                   {@code Authorization: Bearer}
 * @param table      table name; default {@code rate_tick}. Configurable so a
 *                   later rename does not need a code change
 */
@ConfigurationProperties(prefix = "app.realtime")
public record RealtimeProperties(
    boolean enabled,
    String url,
    String serviceKey,
    String table
) {
}
