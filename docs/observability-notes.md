# Ghi chú observability — vì sao có đúng những metric này

Tài liệu này không phải hướng dẫn cài Prometheus. Nó ghi lại **quyết định**:
chọn metric nào, vì sao loại đó, vì sao nhãn đó, đơn vị nào, và lắp vào app ra
sao. Đọc lại sau vài tháng để biết "tại sao" — code thì đã tự nói "cái gì".

Liên quan: [`system-overview.md`](system-overview.md) cho bức tranh thành phần,
`backend/src/main/java/com/ratewatch/backend/metrics/RateWatchMetrics.java` cho
implementation, `monitoring/prometheus.yml` + `docker-compose.yaml` cho phía
scrape.

## 1. Bốn câu hỏi vận hành, không phải bốn metric cho đẹp

Mỗi metric ở đây tồn tại vì có một câu hỏi mà **log không trả lời được** (log
trả lời "chuyện gì đã xảy ra với request này"; metric trả lời "hệ thống đang
như thế nào, theo thời gian"):

| Câu hỏi lúc 3h sáng | Metric trả lời |
|---|---|
| Scheduler còn chạy không, hay đã chết im lặng? | `ratewatch_sync_next_run_timestamp` |
| Nó đang thất bại vì cái gì? | `ratewatch_sync_failures_total{kind}` |
| Tỉ lệ thành công đang xấu đi hay chỉ là một lần lỗi? | `ratewatch_sync_attempts_total{outcome}` + `rate()` |
| Dữ liệu đang cũ bao lâu rồi? | `ratewatch_sync_last_success_timestamp` |
| Redis hỏng thật hay chỉ là cache miss bình thường? | `ratewatch_cache_lookups_total{outcome}` |
| Sync có chậm bất thường không? | `ratewatch_sync_duration_seconds` |

Quy tắc rút ra: **không có câu hỏi vận hành thì không thêm metric.** Một metric
không ai query là một dòng code phải bảo trì miễn phí.

## 2. Metric hiện có

Tên trong code dùng dấu chấm (`ratewatch.sync.attempts`); Prometheus đổi thành
dấu gạch dưới và tự thêm `_total` cho counter, `_seconds` cho timer. Đây là
output thật lấy từ `PrometheusMeterRegistry.scrape()`, không phải suy đoán:

| Tên Prometheus | Loại | Nhãn | Đơn vị | Ghi chú |
|---|---|---|---|---|
| `ratewatch_sync_attempts_total` | counter | `outcome` | lần | 4 giá trị: `saved`, `skipped`, `failed`, `skipped_duplicate` |
| `ratewatch_sync_failures_total` | counter | `kind` | lần | 5 giá trị, khớp `RateApiFailureKind` |
| `ratewatch_sync_duration_seconds` | timer | — | giây | có `_count`, `_sum`, `_max`, và `_bucket{le=...}` vì histogram đã bật (xem §6) |
| `ratewatch_sync_last_success_timestamp` | gauge | — | epoch giây | lần sync **không lỗi** gần nhất |
| `ratewatch_sync_source_updated_timestamp` | gauge | — | epoch giây | `time_last_update_unix` của provider |
| `ratewatch_sync_next_run_timestamp` | gauge | — | epoch giây | lần tick kế tiếp đã lên lịch |
| `ratewatch_cache_lookups_total` | counter | `outcome` | lần | 6 giá trị, allow-list riêng của cache |

Ví dụ render thật (đã gọi `recordAttempt("saved")`, `recordFailure("TRANSPORT")`,
`recordNextRun(...)`, ...):

```text
ratewatch_sync_attempts_total{outcome="failed"} 0.0
ratewatch_sync_attempts_total{outcome="saved"} 1.0
ratewatch_sync_attempts_total{outcome="skipped_duplicate"} 1.0
ratewatch_sync_duration_seconds_count 2
ratewatch_sync_duration_seconds_sum 0.184
ratewatch_sync_failures_total{kind="transport"} 1.0
ratewatch_sync_next_run_timestamp 1.7977284E9
```

Hai chi tiết dễ làm bạn tưởng metric sai: gauge in ra dạng khoa học
(`1.7977284E9`) chứ không phải `1797728400` — cùng một giá trị; và mọi nhãn
trong allow-list đều xuất hiện với giá trị `0.0` ngay từ đầu, vì counter được
đăng ký lúc khởi động chứ không phải lúc tăng lần đầu.

Chi tiết thứ ba chỉ xuất hiện sau khi bật histogram: timer còn sinh ra một loạt
series `ratewatch_sync_duration_seconds_bucket{le="..."}`. Đó là chất liệu để
tính phân vị, không phải metric mới — xem §6.

## 3. Vì sao chọn đúng những metric này (và cố tình bỏ gì)

**Counter cho sự kiện, gauge cho trạng thái.** "Đã có bao nhiêu lần sync" là
sự kiện tích luỹ → counter, để `rate()` tính được tốc độ. "Lần sync kế tiếp là
khi nào" là ảnh chụp hiện tại → gauge; `rate()` trên gauge là vô nghĩa vì nó
không tích luỹ.

**Một counter + nhãn, không phải N counter.** Thay vì
`sync.saved`, `sync.failed`, `sync.duplicate` là ba metric riêng, dùng một
counter với nhãn `outcome`. Lý do thực dụng: thêm một outcome mới không phải
sửa dashboard/alert (query `sum by (outcome)` tự thấy), và `sum()` không cần
nhãn vẫn cho tổng số lần thử.

**Nhãn phải hữu hạn (bounded).** Đây là lý do **không** có nhãn kiểu
`currency`, `fetched_at`, `request_id`, hay `error_message`. Mỗi tổ hợp nhãn là
một time series riêng trong Prometheus; `fetched_at` sẽ tạo một series mới mỗi
lần sync, vài tháng là nổ bộ nhớ. Nhãn ở đây chỉ nhận giá trị từ một danh sách
đóng (`List.of(...)`), và mọi giá trị lạ bị `normalize()` gộp về `unexpected`.

**Cố tình không đo:** số dòng trong `rate_history` (query thẳng Postgres khi
cần, không cần metric), độ trễ Supabase realtime (US-06 chấp nhận "best
effort", đo nó sẽ tạo alert cho thứ được phép hỏng), và latency theo từng
currency (scope chỉ có USD/VND, EUR/VND — nhãn `currency` chỉ tăng
cardinality mà không đổi quyết định nào).

## 4. Năm quyết định và lý do

**(1) Timestamp dùng epoch giây, không phải milli.** PromQL có hàm `time()`
trả về epoch giây. Nếu gauge lưu milli, `time() - ratewatch_sync_last_success_timestamp`
ra âm hàng nghìn giây và alert "dữ liệu cũ" hoặc báo sai liên tục hoặc không
bao giờ báo. Đã từng đúng lỗi này ở `recordNextRun` (`toEpochMilli()`), sửa
thành `getEpochSecond()`. Test `recordNextRunStoresEpochSeconds` dùng instant
có `.999Z` để nếu ai đổi lại đơn vị, test fail ngay chứ không pass lặng lẽ.

**(2) Gauge lưu "đã xảy ra lúc nào", không lưu "cách đây bao lâu".** Lưu
timestamp tuyệt đối để phép tính nằm ở PromQL (`time() - ts`), không nằm trong
app. Nếu app tự tính "cũ bao lâu" thì giá trị đó đóng băng giữa hai lần sync và
sai dần — đúng kiểu metric trông hợp lý nhưng vô dụng.

**(3) Chuẩn hoá nhãn bằng allow-list + `toLowerCase(Locale.ROOT)`.** Scheduler
gửi lên tên enum (`TRANSPORT`); Prometheus convention là chữ thường. Dùng
`Locale.ROOT` chứ không `toLowerCase()` trần: trên máy có default locale
`tr_TR`, `"INVALID_PAYLOAD"` biến thành `"ınvalıd_payload"` (I → ı không chấm),
không khớp allow-list nên rơi vào `unexpected` — metric vẫn chạy nhưng mọi
failure chứa chữ `I` biến mất khỏi dashboard. Đây là bug im lặng đúng nghĩa.

**(4) `attempts{outcome}` không có `unexpected`; giá trị lạ gộp vào `failed`.**
Hai allow-list kia (`FAILURE_KINDS`, `CACHE_OUTCOMES`) có `unexpected` vì ở đó
"không phân loại được" vẫn là thông tin. Với `outcome`, một tick không rõ kết
quả đáng bị đếm là thất bại hơn là biến mất. Cơ chế: `normalize()` trả
`"unexpected"`, map không có key đó nên `getOrDefault` rơi xuống `failed`. Đây
là hành vi **có chủ đích nhưng dễ đọc sai**, đã được pin bằng test
`recordAttemptFoldsAnUnknownOutcomeIntoFailed` — đổi ý thì sửa cả hai chỗ.

**(5) Duration âm thì vẫn tăng counter, chỉ bỏ timer.** Counter đếm sự kiện
"đã có một lần thử", timer đo độ dài — hai chuyện khác nhau. `Timer.record()`
với số âm sẽ làm hỏng phân phối, nên bị chặn; nhưng nếu bỏ luôn counter thì
mất dấu vết một lần thử đã xảy ra. Tách đôi hành vi này được pin bằng
`recordAttemptWithNegativeDurationIncrementsCounterButSkipsTimer`.

## 5. Lắp vào app: chuỗi 4 tầng

```mermaid
flowchart LR
    A["scheduler/cache<br/>gọi metrics.recordX()"] --> B["MeterRegistry<br/>(PrometheusMeterRegistry)"]
    B --> C["GET /api/actuator/prometheus"]
    C --> D["Prometheus<br/>scrape 30s"]
    D --> E["TSDB 15d"]
    E --> F["PromQL / Grafana / alert"]

    classDef app fill:#e8f5e9,stroke:#2e7d32
    classDef obs fill:#e3f2fd,stroke:#1565c0
    class A,B,C app
    class D,E,F obs
```

Điều kiện để chuỗi này chạy, từng mắt một:

1. **ĐO** — `RateWatchMetrics` là `@Component`, nhận `MeterRegistry` và `Clock`
   qua constructor. `Clock` bean có sẵn ở `config/SchedulingConfig` (UTC). Gọi
   `recordX()` ở đúng chỗ nghiệp vụ: scheduler trong `finally` (mọi nhánh đều
   có số), cache ở mỗi nhánh của `getLatest()`.
2. **ĐĂNG** — meter được đăng ký trong constructor, không phải lúc tăng lần
   đầu. Vì vậy trên dashboard thấy đủ series `0.0` từ lúc app mới lên; đó là
   dấu hiệu tốt, không phải lỗi.
3. **ĐẨY** — `spring-boot-starter-actuator` +
   `micrometer-registry-prometheus` (thiếu registry thì endpoint
   `/actuator/prometheus` không tồn tại), `management.endpoints.web.exposure.include:
   health,info,prometheus`, và context path `/api` nên đường dẫn scrape là
   `/api/actuator/prometheus`. Phía Prometheus: `monitoring/prometheus.yml`,
   scrape 30s, retention 15 ngày.
4. **ĐỌC** — PromQL. Counter dùng `rate()` (không đọc giá trị tuyệt đối, vì
   restart làm counter về 0); gauge dùng trực tiếp; timer có count/sum/max cho
   trung bình và có `_bucket` cho phân vị (histogram đã bật — xem §6).

**Bẫy mạng đã từng gặp:** Prometheus chạy trong container, backend chạy trên
host. `targets: ["localhost:8081"]` trong container là chính container đó →
`connection refused`, target `down`, TSDB rỗng, và mọi PromQL trả về "No data"
dù app vẫn xuất metric đúng. Sửa: target `host.docker.internal:8081` +
`extra_hosts: ["host.docker.internal:host-gateway"]`. Cách phân biệt nhanh:
`curl localhost:8081/api/actuator/prometheus` thấy số, nhưng Prometheus UI →
Targets báo `down` ⇒ lỗi ở tầng ĐẨY, không phải tầng ĐO.

## 6. Truy vấn mẫu (đã kiểm chứng với tên thật)

```promql
# Tỉ lệ thành công 5 phút gần nhất (0..1)
sum(rate(ratewatch_sync_attempts_total{outcome="saved"}[5m]))
/
sum(rate(ratewatch_sync_attempts_total[5m]))

# Dữ liệu cũ bao lâu (giây) — dùng được vì gauge lưu epoch giây
time() - ratewatch_sync_last_success_timestamp

# Scheduler có đang bị trễ so với lịch không (>0 là trễ)
time() - ratewatch_sync_next_run_timestamp

# Thất bại theo loại
sum by (kind) (rate(ratewatch_sync_failures_total[5m]))

# Tỉ lệ hit cache
sum(rate(ratewatch_cache_lookups_total{outcome="hit"}[5m]))
/
sum(rate(ratewatch_cache_lookups_total[5m]))

# Thời lượng trung bình mỗi lần sync
rate(ratewatch_sync_duration_seconds_sum[5m])
/
rate(ratewatch_sync_duration_seconds_count[5m])
```

**Bẫy khi biến hai query thời gian thành alert:** gauge khởi tạo bằng `0`, không
phải NaN. Trước lần sync thành công đầu tiên,
`time() - ratewatch_sync_last_success_timestamp` ra cỡ 57 năm, nên một alert
viết ngây thơ sẽ bắn ngay sau khi deploy — và bắn lại sau mỗi lần restart, cho
tới lần tick đầu. `next_run` cũng vậy trước khi tick đầu tiên được lên lịch.
Guard đủ dùng:

```promql
(time() - ratewatch_sync_last_success_timestamp > 7200)
  and (ratewatch_sync_last_success_timestamp > 0)
```

**p95 dùng được.** Histogram đã bật cho đúng timer này ở
`application.yaml:48-51` nên scrape có `_bucket{le=...}`:

```promql
histogram_quantile(0.95,
  sum by (le) (rate(ratewatch_sync_duration_seconds_bucket[5m])))
```

Giá phải trả: mỗi bucket là thêm một series (Prometheus client mặc định sinh
khoảng 12 bucket cho một timer) — với đúng một timer thì không đáng kể, nhưng
đừng bật cho cả chục timer mà không ai query. Tắt flag đó thì query trên trả
rỗng và phải quay lại mean + max.

> Ghi chú lịch sử: bản trước của file này viết "p95 không dùng được" — đúng ở
> thời điểm đó, sai kể từ commit bật histogram. Nếu p95 trả "No data", kiểm tra
> flag này trước khi nghi Prometheus.

## 7. Thêm một metric mới: checklist 5 bước

1. Câu hỏi vận hành nào nó trả lời? Nếu không có alert/dashboard nào dùng → dừng.
2. Loại: sự kiện tích luỹ → counter; ảnh chụp hiện tại → gauge; đo thời gian →
   timer.
3. Nhãn: tập giá trị có hữu hạn và đóng không? Có id/timestamp/error message
   trong đó → sai thiết kế.
4. Đơn vị + tên: thời gian luôn là giây (để khớp `time()`), tên theo
   `ratewatch.<vùng>.<sự_vật>`.
5. Viết test trong `RateWatchMetricsTest` theo pattern "tag đúng = 1, tag khác =
   0" — chỉ test này bắt được sai tên/sai đơn vị, vì test scheduler chỉ verify
   "đã gọi hàm".

## 8. Khung ghi nhớ

**Bốn Đ: ĐO → ĐĂNG → ĐẨY → ĐỌC.** Không thấy số liệu thì đi theo đúng thứ tự
này, dừng ở mắt đầu tiên gãy:

- **ĐO** — code có gọi `recordX()` không? (grep call site; nếu chưa gọi, metric
  tồn tại nhưng luôn 0)
- **ĐĂNG** — meter có được đăng ký lúc khởi động không? (thấy series `0.0`
  trong scrape là có)
- **ĐẨY** — target trong Prometheus có `up` không? (nếu `down`, TSDB rỗng và
  PromQL "No data" là hệ quả, không phải nguyên nhân)
- **ĐỌC** — query có đúng loại không? (`rate()` cho counter, không `rate()` cho
  gauge, `time()` là giây)

Và trước khi viết bất kỳ metric nào, tự hỏi **"metric này thay đổi quyết định
gì lúc 3h sáng?"** — nếu câu trả lời là "chẳng quyết định gì", nó là đồ trang
trí.
