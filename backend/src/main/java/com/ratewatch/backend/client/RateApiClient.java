package com.ratewatch.backend.client;

/**
 * Contract for fetching exchange rates from a provider.
 *
 * <p>Two implementations exist:
 * <ul>
 *   <li>{@link RealRateApiClient} — calls the real HTTP endpoint (default)</li>
 *   <li>{@link MockRateApiClient} — simulates failures for US-09 (profile {@code failure-sim})</li>
 * </ul>
 */
public interface RateApiClient {

  /**
   * Performs one fetch attempt.
   *
   * @return validated response with rates and timestamps
   * @throws RateApiException on any failure — classified by {@link RateApiFailureKind}
   */
  RateApiResponse fetchRate();
}