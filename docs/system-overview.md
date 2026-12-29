# Tổng quan hệ thống RateWatch

Tài liệu này là bức tranh tổng thể của backend hiện tại. Các flow chi tiết
theo từng bước nằm trong [`flows/README.md`](flows/README.md); sơ đồ này tập
trung vào **thành phần nào nói chuyện với thành phần nào** và **dữ liệu đi
theo hướng nào**.

## Sơ đồ tổng thể

```mermaid
flowchart LR
    classDef app fill:#e8f5e9,stroke:#2e7d32,color:#1b1b1b
    classDef store fill:#e3f2fd,stroke:#1565c0,color:#1b1b1b
    classDef ext fill:#fff8e1,stroke:#ef6c00,color:#1b1b1b
    classDef optional stroke-dasharray: 5 5

    subgraph FE["Frontend (ngoài repo)"]
        UI["Dashboard / Browser"]
    end

    subgraph API["Spring Boot API — context path /api"]
        RC["RateController"]
        GEH["GlobalExceptionHandler"]
        ACT["Actuator<br/>health, info, prometheus"]
        ATTR["AttributionProperties<br/>app.attribution"]
    end

    subgraph UC["Use cases — biên transaction"]
        GL["GetLatestRateUseCase"]
        GH["GetRateHistoryUseCase"]
        FR["FetchRateUseCase"]
    end

    subgraph SCH["Scheduler"]
        RFS["RateFetchScheduler"]
        RP["RetryPolicy"]
    end

    subgraph CL["Rate API client"]
        RAC["RateApiClient"]
        REAL["RealRateApiClient<br/>profile !failure-sim"]
        MOCK["MockRateApiClient<br/>profile failure-sim"]
    end

    subgraph CACHE["Cache"]
        LRC["LatestRateCache"]
    end

    subgraph REPO["Persistence"]
        RHR["RateHistoryRepository"]
        SPEC["RateHistorySpecifications"]
    end

    subgraph RT["Realtime — sau commit"]
        RTL["RateTickListener"]
        RTP["RateTickPublisher"]
    end

    subgraph DATA["Data stores"]
        PG[("Postgres<br/>rate_history")]
        RD[("Redis<br/>rate:latest TTL 1h")]
    end

    subgraph EXT["External services"]
        ERA["open.er-api.com"]
        SB["Supabase Cloud<br/>trigger row id=latest"]
        PROM["Prometheus<br/>Grafana: chưa có"]
    end

    UI -->|"GET /api/rates/latest"| RC
    UI -->|"GET /api/rates/history"| RC
    UI -->|"GET /api/rates/attribution"| RC
    RC --> GL
    RC --> GH
    RC -->|"text, url"| ATTR
    RC -.->|"exception"| GEH

    GL --> LRC
    LRC -->|"GET rate:latest"| RD
    LRC -->|"SET TTL"| RD
    LRC -->|"miss hoặc Redis lỗi"| RHR

    GH --> SPEC
    SPEC --> RHR
    RHR --> PG

    RFS -->|"mỗi tick"| FR
    RFS --> RP
    RFS -->|"next_update_at"| RHR
    FR -->|"fetchRate()"| RAC
    RAC --> REAL
    RAC -.-> MOCK
    REAL -->|"GET /latest/USD"| ERA
    FR -->|"exists / save"| RHR
    FR -.->|"RatePersisted<br/>trong transaction"| RTL
    RTL -->|"AFTER_COMMIT"| RTP
    RTP -->|"upsert"| SB

    ACT --> PROM

    class UI,ERA,SB ext
    class RC,GL,GH,FR,RFS,RAC,REAL,LRC,RHR,RTP,ACT,GEH,ATTR app
    class PG,RD store
    class PROM,MOCK,RP,SPEC,RTL optional
```

**Chú thích nét vẽ**

- Nét liền: lời gọi đồng bộ hoặc đọc/ghi dữ liệu trong luồng chính.
- Nét đứt: event sau commit, lựa chọn theo profile, nhánh lỗi, hoặc thành phần
  optional.
- Redis là cache đọc nhanh, không phải nguồn dữ liệu: `LatestRateCache` luôn có
  đường fallback về Postgres.
- Supabase chỉ nhận một trigger row (`id=latest`), không lưu toàn bộ lịch sử.

## Các luồng chính

1. **Ingest theo lịch:** `RateFetchScheduler` gọi `FetchRateUseCase`; use case
   gọi `RateApiClient` (thật hoặc mock theo profile), kiểm tra trùng theo
   `fetched_at`, lưu vào Postgres, rồi publish `RatePersisted`.
2. **Đọc tỷ giá mới nhất:** `RateController` → `GetLatestRateUseCase` →
   `LatestRateCache`. Cache đọc Redis trước; miss hoặc Redis lỗi thì đọc
   Postgres và ghi lại Redis nếu có thể.
3. **Đọc lịch sử:** `RateController` → `GetRateHistoryUseCase` →
   `RateHistorySpecifications` + `RateHistoryRepository` → Postgres.
4. **Realtime:** sau khi transaction commit, `RateTickListener` gọi
   `RateTickPublisher` để upsert row `latest` lên Supabase. Lỗi ở nhánh này chỉ
   được log, không làm fail lần sync đã commit.
5. **Lỗi HTTP:** exception từ controller/use case đi qua
   `GlobalExceptionHandler` để trả `ErrorResponse` thống nhất.

## US nằm ở đâu

| US | Thành phần chính | Ghi chú xác minh |
|---|---|---|
| US-01 | `RealRateApiClient`, `RateApiResponse` | Có code parse rates + hai timestamp; hiện chưa có test class riêng cho client |
| US-02 | `RateFetchScheduler`, `ScheduleProperties`, `RateHistoryRepository.findTopByOrderByFetchedAtDesc` | Có test scheduler; delay được clamp theo min/max |
| US-03 | `RetryPolicy`, nhánh retry trong scheduler | Có test retry/backoff; mọi `HTTP_STATUS` hiện đều retryable |
| US-04 | `FetchRateUseCase`, `RateHistoryRepository`, `V1__init.sql` | Có test use case và test unique constraint `fetched_at` |
| US-05 | `LatestRateCache`, `GetLatestRateUseCase`, Redis | Có unit test và integration test Redis/Postgres fallback |
| US-06 | `RatePersisted`, `RateTickListener`, `RateTickPublisher` | Có test listener/publisher; không gọi Supabase thật trong test |
| US-07 | `RateController` (`/api/rates/latest`, `/api/rates/history`), `GlobalExceptionHandler` | Có integration test cho API và lỗi validate |
| US-08 | `RateController` (`/api/rates/attribution`), `AttributionProperties` | Backend đã xong; phần render trên UI nằm ngoài repo này |
| US-09 | `MockRateApiClient`, profile `failure-sim` | Có code và notebook mô phỏng; chưa có test tự động riêng cho mock |
| US-10 | `.github/workflows/` (5 workflow) | Có: build+test → push image tag `sha-<short>` → deploy qua Tailscale SSH + health gate 60×3s (job fail nếu healthcheck không `UP`); rollback mới dừng ở in hint, chưa tự động |

## Điểm cần lưu ý khi đọc code

- `MockRateApiClient` đọc mode qua `app.failure-sim.mode` (env
  `FAILURE_SIM_MODE`), mặc định `SUCCESS`. Giá trị không hợp lệ làm app fail
  ngay lúc startup — cố ý, để một lần "simulate" không thể âm thầm thành công.
- `RateApiResponse` vẫn còn Javadoc nói US-08 nằm ở frontend; hiện backend đã có
  endpoint attribution riêng.
- Khi `app.realtime.enabled=false`, listener/publisher bỏ qua việc gọi Supabase.
- Một số tài liệu cũ trong `deployment-overview/` còn nhắc các blocker đã được
  xử lý (ví dụ Redis client, Flyway); nên đối chiếu `backend/pom.xml` và
  `application*.yaml` trước khi dùng làm checklist deploy.
