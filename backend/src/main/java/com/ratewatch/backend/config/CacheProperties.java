package com.ratewatch.backend.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Binds {@code app.cache.*}.
 *
 * <p>Two values, and the second one is the interesting decision:
 *
 * <ul>
 *   <li>{@code key} — a plain constant, but configuration rather than a
 *       {@code static final String} so that renaming it during a deploy does
 *       not require a code change, and so tests can point at a throwaway key.
 *       One key only: the scope is USD/VND and EUR/VND, so there is no
 *       per-currency fan-out to design for yet.</li>
 *   <li>{@code ttl} — the <b>maximum staleness window</b>. Read it that way,
 *       not as "how long the data lives": with cache-aside, a rate written by
 *       the scheduler is invisible to readers until the cached copy expires.
 *       The provider refreshes about once a day; a TTL near that value means
 *       the dashboard can serve day-old data without saying so.</li>
 * </ul>
 *
 * <p>No {@code @DefaultValue}: like {@link ScheduleProperties}, the values live
 * in application.yaml so they can be tuned without a rebuild, and a missing key
 * fails at startup rather than silently choosing a number nobody remembers.
 */
@ConfigurationProperties(prefix = "app.cache")
public record CacheProperties(
    String key,
    Duration ttl
) {
}
