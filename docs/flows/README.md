# Các flow quan trọng của RateWatch

Thư mục này chứa sơ đồ Mermaid cho những flow đang chạy trong code hiện tại.
Mỗi flow là một file `.mmd` riêng để có thể render trực tiếp (VS Code
Mermaid extension, mermaid.live, `mmdc`, ...). Mô tả ngắn và nguồn tham chiếu
được ghi ở file này.

Sơ đồ kiến trúc tổng thể (các thành phần và hướng giao tiếp) nằm ở
[`../system-overview.md`](../system-overview.md).

## Quy ước

- Sơ đồ mô tả **code hiện tại**, không mô tả scope tương lai.
- Số dòng trong nguồn là tại thời điểm viết tài liệu
  (commit `2972ef7` cộng thay đổi nhỏ chưa commit ở
  `GetLatestRateUseCase` / `GetRateHistoryUseCase`).
- Flow gọi HTTP nội bộ đều đi qua context path `/api`
  (`server.servlet.context-path`, `application.yaml:35-40`).

## Danh sách flow

| # | Sơ đồ | Mô tả ngắn |
|---|---|---|
| 1 | [01-scheduler-loop.mmd](01-scheduler-loop.mmd) | Vòng lặp tự lên lịch: bootstrap → tick → chọn `nextRunAt` khi thành công/thất bại → schedule tick kế tiếp |
| 2 | [02-rate-api-client.mmd](02-rate-api-client.mmd) | Gọi API tỷ giá: client thật validate payload + phân loại lỗi; client mock cho kịch bản failure-sim |
| 3 | [03-fetch-persist-dedup.mmd](03-fetch-persist-dedup.mmd) | Một lần fetch: kiểm tra trùng, tạo entity, insert Postgres, publish event sau commit |
| 4 | [04-retry-backoff.mmd](04-retry-backoff.mmd) | Quyết định retry/backoff: loại lỗi, số lần thử, exponential + jitter + cap |
| 5 | [05-latest-rate-cache-read.mmd](05-latest-rate-cache-read.mmd) | Đọc tỷ giá mới nhất: Redis hit/miss, fallback Postgres, xử lý lỗi Redis |
| 6 | [06-rate-history-api.mmd](06-rate-history-api.mmd) | API lịch sử: validate filter, phân trang/sort, query specification, map response |
| 7 | [07-realtime-publish.mmd](07-realtime-publish.mmd) | Sau khi commit: listener AFTER_COMMIT gọi Supabase, lỗi chỉ log và không làm fail sync |
| 8 | [08-error-mapping.mmd](08-error-mapping.mmd) | Map exception → `ErrorCode`/HTTP status → `ErrorResponse` |
| 9 | [09-startup-deployment.mmd](09-startup-deployment.mmd) | Khởi động stack Docker: Postgres/Redis healthy → backend → Flyway → scheduler tick đầu tiên |

---

## 1. Vòng lặp scheduler (`01-scheduler-loop.mmd`)

**Mô tả ngắn:** Sau `ApplicationReadyEvent`, scheduler chạy tick đầu tiên ngay.
Mỗi tick gọi `FetchRateUseCase`; thành công thì đọc `next_update_at` của row mới
nhất trong Postgres, thất bại thì dùng retry delay hoặc fallback delay. Dù kết
quả gì, `finally` vẫn đăng ký tick kế tiếp, và delay bị clamp trong
`[minDelay, maxDelay]`.

**Nguồn:**
- [`backend/src/main/java/com/ratewatch/backend/scheduler/RateFetchScheduler.java`](../../backend/src/main/java/com/ratewatch/backend/scheduler/RateFetchScheduler.java)
  — `bootstrap()` tại `:54-70`, `tick()` tại `:72-132`,
  `resolveNextDelay()` tại `:139-153`, `clamp()` tại `:155-165`,
  `scheduleNextRun()` tại `:177-183`.
- [`backend/src/main/java/com/ratewatch/backend/config/SchedulingConfig.java`](../../backend/src/main/java/com/ratewatch/backend/config/SchedulingConfig.java)
  — một scheduler thread, `Clock` UTC.
- [`backend/src/main/java/com/ratewatch/backend/config/ScheduleProperties.java`](../../backend/src/main/java/com/ratewatch/backend/config/ScheduleProperties.java)
  — `fallbackDelay`, `minDelay`, `maxDelay`, `enabled`.
- [`backend/src/main/resources/application.yaml`](../../backend/src/main/resources/application.yaml) — `:61-71`.
- [`notebook/2026-11-28-RateFetchScheduler.md`](../../notebook/2026-11-28-RateFetchScheduler.md)
  — các invariant: luôn schedule successor, clamp delay, try/finally chống overlap.

**Điểm cần biết:** `scheduleNextRun()` bắt `TaskRejectedException` và chỉ log
warn; nếu task bị reject vì lý do khác shutdown thì chuỗi scheduler dừng và
không tự hồi phục.

---

## 2. Client gọi API tỷ giá (`02-rate-api-client.mmd`)

**Mô tả ngắn:** `RealRateApiClient` gọi
`GET {base-url}/latest/{baseCurrency}`, sau đó kiểm tra `result == "success"`
và các field bắt buộc (`base_code`, `rates.VND`, `rates.EUR`,
`time_last_update_unix`). Mọi lỗi transport/HTTP/payload được chuyển thành
`RateApiException` kèm `RateApiFailureKind`. Khi profile `failure-sim` bật,
`MockRateApiClient` thay thế client thật để mô phỏng từng loại lỗi.

**Nguồn:**
- [`backend/src/main/java/com/ratewatch/backend/client/RealRateApiClient.java`](../../backend/src/main/java/com/ratewatch/backend/client/RealRateApiClient.java)
  — `fetchRate()` `:46-51`, `request()` `:60-92`, `requireSuccess()` `:99-103`,
  `requireUsable()` `:114-131`.
- [`backend/src/main/java/com/ratewatch/backend/client/MockRateApiClient.java`](../../backend/src/main/java/com/ratewatch/backend/client/MockRateApiClient.java)
  — `fetchRate()` `:50-70`, `parseMode()` `:72-86`.
- [`backend/src/main/java/com/ratewatch/backend/client/RateApiException.java`](../../backend/src/main/java/com/ratewatch/backend/client/RateApiException.java),
  [`RateApiFailureKind.java`](../../backend/src/main/java/com/ratewatch/backend/client/RateApiFailureKind.java),
  [`RateApiResponse.java`](../../backend/src/main/java/com/ratewatch/backend/client/RateApiResponse.java).
- [`backend/src/main/java/com/ratewatch/backend/config/RestClientConfig.java`](../../backend/src/main/java/com/ratewatch/backend/config/RestClientConfig.java)
  — timeout connect 3s / read 10s; base URL và timeout lấy từ config.
- [`backend/src/main/resources/application.yaml`](../../backend/src/main/resources/application.yaml) — `:52-59`.

**Điểm cần biết:** `MockRateApiClient` chọn mode qua `app.failure-sim.mode`
(env `FAILURE_SIM_MODE`), mặc định `SUCCESS`. Mode được đọc một lần lúc
startup; giá trị sai làm app fail thay vì quay về `SUCCESS`.

---

## 3. Fetch → persist → dedup (`03-fetch-persist-dedup.mmd`)

**Mô tả ngắn:** Trong một transaction, use case gọi client, lấy `fetchedAt` từ
`time_last_update_unix`, kiểm tra `existsByFetchedAt` để skip sớm, kiểm tra lại
VND/EUR, dựng `RateHistory` (tính `eurToVnd = usdToVnd / usdToEur`), lưu vào
Postgres, rồi publish `RatePersisted` với value `LatestRate` để listener chạy sau
commit. Nếu insert đụng `UNIQUE (fetched_at)` do race, exception nổi lên
scheduler và được xử lý như `SKIPPED_DUPLICATE`.

**Nguồn:**
- [`backend/src/main/java/com/ratewatch/backend/usecase/FetchRateUseCase.java`](../../backend/src/main/java/com/ratewatch/backend/usecase/FetchRateUseCase.java)
  — `execute()` `:34-81`; dedup `:43-46`; kiểm tra payload `:48-57`;
  `create/save/publish` `:63-76`.
- [`backend/src/main/java/com/ratewatch/backend/entity/RateHistory.java`](../../backend/src/main/java/com/ratewatch/backend/entity/RateHistory.java)
  — `create()` và cách tính `eurToVnd`.
- [`backend/src/main/java/com/ratewatch/backend/repository/RateHistoryRepository.java`](../../backend/src/main/java/com/ratewatch/backend/repository/RateHistoryRepository.java)
  — `existsByFetchedAt`, `findTopByOrderByFetchedAtDesc`.
- [`backend/src/main/resources/db/migration/V1__init.sql`](../../backend/src/main/resources/db/migration/V1__init.sql)
  — `UNIQUE (fetched_at)`, index `fetched_at desc`.
- [`backend/src/main/java/com/ratewatch/backend/usecase/RatePersisted.java`](../../backend/src/main/java/com/ratewatch/backend/usecase/RatePersisted.java)
  — event payload là `LatestRate`, không phải entity.
- [`AGENTS.md`](../../AGENTS.md) §8 — quyết định dedup: fail loudly + catch ở scheduler.

**Điểm cần biết:** `existsByFetchedAt` chỉ là đường tắt; `UNIQUE (fetched_at)`
mới là guarantee thật. Nếu `RateHistory.create()` ném
`IllegalArgumentException` (ví dụ giá trị không > 0), exception đó đi vào nhánh
`Exception` khác của scheduler.

---

## 4. Retry / backoff (`04-retry-backoff.mmd`)

**Mô tả ngắn:** `RetryPolicy.nextDelay(attempt, kind)` chỉ retry với
`TRANSPORT` và `HTTP_STATUS`; `PROVIDER_REJECTED` / `INVALID_PAYLOAD` trả
`null` ngay. Delay = `min(initialDelay * multiplier^attempt, maxDelay)` nhân
jitter ±`jitterFactor`, rồi cap lần cuối bằng `maxDelay`. Scheduler tăng
`consecutiveFailures` sau mỗi lần đặt retry; thành công hoặc gặp permanent
failure thì reset về 0.

**Nguồn:**
- [`backend/src/main/java/com/ratewatch/backend/config/RetryPolicy.java`](../../backend/src/main/java/com/ratewatch/backend/config/RetryPolicy.java)
  — `nextDelay()` `:40-59`, `isRetryable()` `:62-68`.
- [`backend/src/main/java/com/ratewatch/backend/config/RetryProperties.java`](../../backend/src/main/java/com/ratewatch/backend/config/RetryProperties.java)
  — validation cho `maxAttempts`, `multiplier`, `jitterFactor`.
- [`backend/src/main/java/com/ratewatch/backend/config/RetryConfig.java`](../../backend/src/main/java/com/ratewatch/backend/config/RetryConfig.java)
  — đăng ký `RetryPolicy` như bean.
- [`backend/src/main/java/com/ratewatch/backend/scheduler/RateFetchScheduler.java`](../../backend/src/main/java/com/ratewatch/backend/scheduler/RateFetchScheduler.java)
  — nhánh `RateApiException` tại `:83-101`.
- [`backend/src/main/resources/application.yaml`](../../backend/src/main/resources/application.yaml) — `:73-84`
  (mặc định: 5 attempts, 30s, x2, cap 30m, jitter 0.1).

**Điểm cần biết:** `attempt` là 0-based. `httpStatus` hiện không phân biệt 4xx
và 5xx: mọi `HTTP_STATUS` đều retryable (comment ghi 5xx và 429, là mục có thể
tinh chỉnh sau).

---

## 5. Đọc tỷ giá mới nhất + cache (`05-latest-rate-cache-read.mmd`)

**Mô tả ngắn:** `GET /api/rates/latest` gọi `GetLatestRateUseCase`, use case
chỉ đọc `LatestRateCache`. Cache thử Redis key `app.cache.key` (`rate:latest`);
hit thì trả luôn, miss thì đọc Postgres row mới nhất và ghi lại Redis với TTL.
Nếu Redis lỗi (`DataAccessException`) hoặc value hỏng
(`SerializationException`), cache log rồi fallback Postgres; ở hai nhánh lỗi này
không ghi lại Redis. Nếu cả hai tầng đều rỗng, use case ném
`UseCaseException.rateHistoryNotFound` → HTTP 404.

**Nguồn:**
- [`backend/src/main/java/com/ratewatch/backend/api/controller/RateController.java`](../../backend/src/main/java/com/ratewatch/backend/api/controller/RateController.java)
  — `getLatestHistory()` `:29-37`.
- [`backend/src/main/java/com/ratewatch/backend/usecase/GetLatestRateUseCase.java`](../../backend/src/main/java/com/ratewatch/backend/usecase/GetLatestRateUseCase.java)
  — `execute()` `:16-24`.
- [`backend/src/main/java/com/ratewatch/backend/cache/LatestRateCache.java`](../../backend/src/main/java/com/ratewatch/backend/cache/LatestRateCache.java)
  — `getLatest()` `:87-187`.
- [`backend/src/main/java/com/ratewatch/backend/cache/LatestRate.java`](../../backend/src/main/java/com/ratewatch/backend/cache/LatestRate.java)
  — value object được cache.
- [`backend/src/main/java/com/ratewatch/backend/config/CacheProperties.java`](../../backend/src/main/java/com/ratewatch/backend/config/CacheProperties.java)
  và [`RedisConfig.java`](../../backend/src/main/java/com/ratewatch/backend/config/RedisConfig.java)
  — key/TTL và JSON serializer.
- [`backend/src/main/resources/application.yaml`](../../backend/src/main/resources/application.yaml)
  — Redis timeout `:21-33`; cache key/TTL `:86-101`.

**Điểm cần biết:** Redis không có persistence (xem compose); TTL là giới hạn độ
trễ chấp nhận được. Ghi rate mới không cập nhật Redis, nên một row mới có thể
chưa hiển thị cho tới khi TTL hết hoặc cache bị evict.

---

## 6. API lịch sử (`06-rate-history-api.mmd`)

**Mô tả ngắn:** `GET /api/rates/history` bind query vào `HistoryFilter` (mặc
định `pageNo=0`, `pageSize=10`, `sortBy=fetchedAt`, `sortDir=DESC`). Controller
kiểm tra `sortDir`, chuyển sang `RateHistoryQuery`, use case validate khoảng
ngày, phân trang, sort field/direction, dựng `PageRequest` có tie-breaker
`Sort.by("id")`, query bằng `RateHistorySpecifications.byQuery`, rồi map sang
`RateHistoryPageResult` / `PageResponse`.

**Nguồn:**
- [`backend/src/main/java/com/ratewatch/backend/api/controller/RateController.java`](../../backend/src/main/java/com/ratewatch/backend/api/controller/RateController.java)
  — `getHistory()` `:39-53`, `toQuery()` `:55-64`, `toPageResponse()` `:66-79`,
  `validateApiFilter()` `:98-102`, `mapUseCaseException()` `:104-114`.
- [`backend/src/main/java/com/ratewatch/backend/api/dto/HistoryFilter.java`](../../backend/src/main/java/com/ratewatch/backend/api/dto/HistoryFilter.java)
  — default query params.
- [`backend/src/main/java/com/ratewatch/backend/usecase/GetRateHistoryUseCase.java`](../../backend/src/main/java/com/ratewatch/backend/usecase/GetRateHistoryUseCase.java)
  — `execute()` `:25-42`, `validateQuery()` `:44-70`.
- [`backend/src/main/java/com/ratewatch/backend/usecase/dto/RateHistoryQuery.java`](../../backend/src/main/java/com/ratewatch/backend/usecase/dto/RateHistoryQuery.java).
- [`backend/src/main/java/com/ratewatch/backend/specification/RateHistorySpecifications.java`](../../backend/src/main/java/com/ratewatch/backend/specification/RateHistorySpecifications.java)
  — lọc `from`/`to` theo `fetchedAt`.

**Điểm cần biết:** Sort field chỉ cho phép `fetchedAt` và `createdAt`;
`pageSize` bị giới hạn 1..100. Response lịch sử chỉ trả `usdToVnd`,
`eurToVnd`, `fetchedAt` (không trả `nextUpdateAt`).

---

## 7. Realtime sau commit (`07-realtime-publish.mmd`)

**Mô tả ngắn:** `FetchRateUseCase` publish `RatePersisted` **bên trong**
transaction. `RateTickListener` dùng
`@TransactionalEventListener(AFTER_COMMIT)` nên chỉ chạy sau khi row đã commit;
nếu transaction hiện tại không có thì event bị bỏ qua. Listener kiểm tra
`realtime.enabled`, gọi `RateTickPublisher`; publisher upsert một row cố định
`id='latest'` lên Supabase qua PostgREST với header
`Prefer: resolution=merge-duplicates,return=minimal`. Mọi lỗi mạng/HTTP đều
được publisher bắt và log, không ném ra ngoài.

**Nguồn:**
- [`backend/src/main/java/com/ratewatch/backend/usecase/FetchRateUseCase.java`](../../backend/src/main/java/com/ratewatch/backend/usecase/FetchRateUseCase.java)
  — publish event `:66-76`.
- [`backend/src/main/java/com/ratewatch/backend/usecase/RatePersisted.java`](../../backend/src/main/java/com/ratewatch/backend/usecase/RatePersisted.java).
- [`backend/src/main/java/com/ratewatch/backend/realtime/RateTickListener.java`](../../backend/src/main/java/com/ratewatch/backend/realtime/RateTickListener.java)
  — `onRatePersisted()` `:71-90`.
- [`backend/src/main/java/com/ratewatch/backend/realtime/RateTickPublisher.java`](../../backend/src/main/java/com/ratewatch/backend/realtime/RateTickPublisher.java)
  — `publish()` `:97-159`, `catch` các loại lỗi `:138-158`.
- [`backend/src/main/java/com/ratewatch/backend/realtime/RateTick.java`](../../backend/src/main/java/com/ratewatch/backend/realtime/RateTick.java)
  — `LATEST_ROW_ID = "latest"`, JSON field snake_case, `updated_at` do sender set.
- [`backend/src/main/java/com/ratewatch/backend/realtime/RealtimeProperties.java`](../../backend/src/main/java/com/ratewatch/backend/realtime/RealtimeProperties.java)
  và `application.yaml:103-117` — flag `enabled`, URL, service key, table.

**Điểm cần biết:** Vì publisher nuốt lỗi và return bình thường, listener vẫn
chạy dòng `log.info("rate_realtime.sent ...")` sau khi publisher đã log
`rejected`/`unavailable`. Khi đọc log, ưu tiên log của publisher; `enabled` được
kiểm tra hai lần (listener và publisher) như kill switch.

---

## 8. Map lỗi HTTP (`08-error-mapping.mmd`)

**Mô tả ngắn:** Controller map `UseCaseException` sang `AppException` theo
`code`; `GlobalExceptionHandler` map `AppException` theo `ErrorCode.status`
(400/404/500), map `MethodArgumentNotValidException` → `INVALID_REQUEST` 400,
map `RateApiException` theo `kind` (transport/http → 503, payload/provider →
502), còn lại → `INTERNAL_ERROR` 500. Mọi response lỗi dùng chung
`ErrorResponse`.

**Nguồn:**
- [`backend/src/main/java/com/ratewatch/backend/api/error/GlobalExceptionHandler.java`](../../backend/src/main/java/com/ratewatch/backend/api/error/GlobalExceptionHandler.java)
  — các handler tại `:36-104`.
- [`backend/src/main/java/com/ratewatch/backend/api/error/ErrorCode.java`](../../backend/src/main/java/com/ratewatch/backend/api/error/ErrorCode.java)
  — code, HTTP status, default message.
- [`backend/src/main/java/com/ratewatch/backend/api/error/AppException.java`](../../backend/src/main/java/com/ratewatch/backend/api/error/AppException.java),
  [`ErrorResponse.java`](../../backend/src/main/java/com/ratewatch/backend/api/error/ErrorResponse.java).
- [`backend/src/main/java/com/ratewatch/backend/usecase/UseCaseException.java`](../../backend/src/main/java/com/ratewatch/backend/usecase/UseCaseException.java).
- [`backend/src/main/java/com/ratewatch/backend/api/controller/RateController.java`](../../backend/src/main/java/com/ratewatch/backend/api/controller/RateController.java)
  — `mapUseCaseException()` `:104-114`.

**Điểm cần biết:** Hiện chưa có endpoint nào gọi provider trực tiếp, nên nhánh
`RateApiException` trong handler chỉ là chuẩn bị cho request-triggered call sau
này. `@ExceptionHandler(Exception.class)` hiện bắt cả lỗi framework (405/415/
JSON lỗi) và trả 500; đây là TODO đã ghi trong handler.

---

## 9. Khởi động / deploy (`09-startup-deployment.mmd`)

**Mô tả ngắn:** `docker compose up -d` khởi động Postgres và Redis trước; backend
chờ cả hai healthy rồi mới start với profile `prod`. Backend chạy Flyway
(`V1__init.sql`) và Hibernate `ddl-auto: validate`, sau đó
`ApplicationReadyEvent` kích hoạt scheduler tick ngay. Mọi port publish đều bind
`127.0.0.1`; truy cập từ máy dev qua SSH tunnel. Backend gọi ra ngoài tới
open.er-api.com và (nếu bật) Supabase.

**Nguồn:**
- [`deployment-overview/compose/docker-compose.yml`](../../deployment-overview/compose/docker-compose.yml)
  — service `postgres`, `redis`, `backend`, `depends_on: service_healthy`,
  port loopback, healthcheck.
- [`deployment-overview/README.md`](../../deployment-overview/README.md) —
  topology, container inventory, thứ tự khởi động.
- [`deployment-overview/02-compose-data-services.md`](../../deployment-overview/02-compose-data-services.md),
  [`03-backend-service.md`](../../deployment-overview/03-backend-service.md),
  [`04-ssh-access-model.md`](../../deployment-overview/04-ssh-access-model.md),
  [`06-operations-runbook.md`](../../deployment-overview/06-operations-runbook.md).
- [`backend/src/main/resources/application.yaml`](../../backend/src/main/resources/application.yaml)
  — Flyway `:13-17`, JPA `:5-7`, context path `:35-40`.
- [`backend/src/main/resources/db/migration/V1__init.sql`](../../backend/src/main/resources/db/migration/V1__init.sql).
- [`backend/src/main/java/com/ratewatch/backend/scheduler/RateFetchScheduler.java`](../../backend/src/main/java/com/ratewatch/backend/scheduler/RateFetchScheduler.java)
  — `bootstrap()` `:54-70`.

**Điểm cần biết:** Khi backend restart, `next_run_at` trong bộ nhớ bị mất nên
scheduler tick ngay thay vì chờ; dedup `fetched_at` trong use case hấp thụ lần
fetch trùng. Nếu `app.schedule.enabled=false`, scheduler chỉ log
`rate_scheduler.disabled` và không schedule.

---

## Ghi chú phạm vi

- Các flow thuộc frontend (ví dụ attribution US-08) không có trong repo này nên
  không được vẽ.
- CI/CD (US-10) nằm ở `.github/workflows/` (build+test, docker push, deploy,
  release). Đó là flow của công cụ, không phải flow runtime của app, nên không
  vẽ ở đây; thứ tự job đọc trực tiếp từ tên workflow.
- Nếu muốn thêm flow khác (ví dụ race condition giữa hai instance backend, hay
  luồng backup/restore), nên tách thành file `.mmd` mới và bổ sung bảng trên.
