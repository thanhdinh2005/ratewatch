package com.ratewatch.backend.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Binds {@code app.retry.*}.
 *
 * <p>Exponential backoff: {@code delay = min(initialDelay * multiplier^attempt, maxDelay)}
 * with optional jitter {@code ± jitterFactor}.
 *
 * <p>Per-kind policy: only {@link com.ratewatch.backend.client.RateApiFailureKind#TRANSPORT}
 * and {@link com.ratewatch.backend.client.RateApiFailureKind#HTTP_STATUS} are
 * retryable. {@code PROVIDER_REJECTED} and {@code INVALID_PAYLOAD} are permanent.
 *
 * <p>An "incident" = consecutive failed ticks until the first success resets the counter.
 * After {@code maxAttempts} failures, the scheduler stops retrying and waits for the
 * next scheduled tick (which uses {@code fallbackDelay} from {@link ScheduleProperties}).
 *
 * <p><b>Validation matters here.</b> These numbers feed directly into arithmetic
 * on instants, so a bad value is not cosmetic:
 * <ul>
 *   <li>{@code maxAttempts} below 1 means "never retry", which is legal but you
 *       should say so on purpose.</li>
 *   <li>{@code multiplier} below 1 shrinks the delay each attempt — the opposite
 *       of backoff, and a hot loop with jitter on top.</li>
 *   <li>{@code jitterFactor} at or above 1 makes {@code delay * (1 - factor)}
 *       negative, and a negative delay means the next tick is scheduled in the
 *       past, i.e. it fires immediately. {@code @DecimalMax("0.99")} is the guard.</li>
 * </ul>
 */
@Validated
@ConfigurationProperties(prefix = "app.retry")
public record RetryProperties(
        @Min(1) int maxAttempts,
        @NotNull Duration initialDelay,
        @DecimalMin("1.0") double multiplier,
        @NotNull Duration maxDelay,
        @DecimalMin("0.0") @DecimalMax("0.99") double jitterFactor
) {
}
