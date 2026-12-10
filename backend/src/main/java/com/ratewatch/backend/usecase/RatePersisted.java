package com.ratewatch.backend.usecase;

import com.ratewatch.backend.cache.LatestRate;

/**
 * "A new rate row was committed." Published inside {@code FetchRateUseCase}'s
 * transaction, handled after it commits.
 *
 * <p>Exists as a separate type rather than passing {@code RateHistory} because
 * an event outlives its transaction: the entity is detached by the time the
 * listener runs, and detached entities invite lazy-loading surprises. {@link
 * LatestRate} is a plain immutable value, safe to hand to another layer.
 *
 * <p>New to you: Spring's default event dispatch is synchronous and in-process.
 * Marking the listener {@code @TransactionalEventListener(AFTER_COMMIT)} is what
 * delays it until the row is durable — without that annotation the listener
 * would run during save() and could announce a rate that later rolls back.
 */
public record RatePersisted(LatestRate rate) {
}
