# Flow drill — 6 tình huống đầu

Ghi lại 6 tình huống luyện tập với các flow của RateWatch. Mỗi mục gồm
tình huống, điểm chốt và nguồn trong code.

## 1. `/latest` trả giá cũ dù `rate_history` có row mới

**Tình huống:** fetch thành công, history có row mới, `/api/rates/latest`
vẫn trả giá cũ, scheduler không lỗi.

**Điểm chốt:** write path chỉ ghi Postgres, không SET/DEL Redis. Redis đang
HIT key `rate:latest` nên trả giá cũ tới khi TTL hết hoặc key bị evict.
Nhánh SET trong `LatestRateCache.getLatest()` chỉ chạy khi cache miss.

**Nguồn:** `usecase/FetchRateUseCase.java`,
`cache/LatestRateCache.java`, flow `docs/flows/05-latest-rate-cache-read.mmd`.

## 2. Retry vẫn tiếp tục mỗi giờ sau 5 lần thất bại

**Tình huống:** mất mạng 3 giờ, log có 5 lần retry theo backoff rồi mỗi giờ
vẫn có tick thất bại.

**Điểm chốt:** không phải lỗi. `RetryPolicy.nextDelay()` trả `null` khi
`attempt >= maxAttempts`; scheduler reset `consecutiveFailures = 0` và dùng
`fallbackDelay` (mặc định 1h). Chu kỳ lặp lại: 5 lần backoff → 1h → 5 lần
backoff → ...

**Nguồn:** `config/RetryPolicy.java`, `scheduler/RateFetchScheduler.java`,
flow `docs/flows/01-scheduler-loop.mmd` và `04-retry-backoff.mmd`.

## 3. Log `rate_realtime.sent` nhưng dashboard không cập nhật

**Tình huống:** dashboard không đổi, log có `rate_realtime.sent`, không có
WARN/ERROR từ listener.

**Điểm chốt:** có hai dòng cùng tên. Publisher nuốt lỗi HTTP/mạng và chỉ log
`rate_realtime.rejected` / `rate_realtime.unavailable`; listener vẫn log
`rate_realtime.sent fetchedAt=...` (không có `updatedAt`). Dấu hiệu đáng tin
là log của publisher có `updatedAt=` (chỉ chạy sau khi request 2xx).

**Nguồn:** `realtime/RateTickListener.java`,
`realtime/RateTickPublisher.java`, flow `docs/flows/07-realtime-publish.mmd`.

## 4. Failure simulation không kích hoạt

**Tình huống:** đặt `app.failure-sim.mode: TRANSPORT`, chạy profile
`failure-sim`, mock vẫn trả payload thành công.

**Điểm chốt:** mock đọc `mode` từ query parameter trong
`app.api.base-url` (ví dụ `https://mock?mode=TRANSPORT`), không đọc
`app.failure-sim.mode`. Javadoc của `MockRateApiClient` đang ghi lệch với
code. Mode thiếu/không parse được thì mock trả `SUCCESS`.

**Nguồn:** `client/MockRateApiClient.java`, `application.yaml`, flow
`docs/flows/02-rate-api-client.mmd`.

## 5. Restart xong tick mỗi phút với `SKIPPED_DUPLICATE`

**Tình huống:** restart lúc 10:00, log tick ngay và lặp mỗi phút với
`outcome=SKIPPED_DUPLICATE`, `fetchedAt` không đổi.

**Điểm chốt:** `SKIPPED_DUPLICATE` không set `nextRunAt`, nên đi vào
`finally` và đọc `next_update_at` của row mới nhất. Field này đã cũ (difference
< `minDelay`) nên bị clamp về `minDelay` = 1 phút. Không vô hạn: khi provider
có bản mới, fetch thành công và `nextRunAt` đi theo `next_update_at` mới.

**Nguồn:** `scheduler/RateFetchScheduler.java` (`resolveNextDelay`,
`clamp`), `usecase/FetchRateUseCase.java`, flow
`docs/flows/01-scheduler-loop.mmd` và `03-fetch-persist-dedup.mmd`.

## 6. `PROVIDER_REJECTED` và `HTTP_STATUS` có retry khác nhau không?

**Tình huống:** provider trả HTTP 200 với `{"result":"error"}` một lần, và
HTTP 401 một lần khác.

**Điểm chốt:**
- `result != "success"` → `PROVIDER_REJECTED`; không retry, scheduler dùng
  `fallbackDelay`.
- HTTP 401 → `HTTP_STATUS`; retryable, retry 5 lần theo backoff rồi fallback.
- `GlobalExceptionHandler` không tham gia vào đường scheduler; nó chỉ xử lý
  request của controller.

**Nguồn:** `client/RealRateApiClient.java` (`requireSuccess`),
`config/RetryPolicy.java` (`isRetryable`), `scheduler/RateFetchScheduler.java`,
flow `docs/flows/02-rate-api-client.mmd`, `04-retry-backoff.mmd`,
`08-error-mapping.mmd`.
