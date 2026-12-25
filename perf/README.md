# perf/ — load testing (k6)

Separate compose project (`ratewatch-perf`) against the production
simulation. Nothing here is referenced by `docker-compose.prod.yaml` or by CI.

## Run

The prod stack must be up and its backend healthy first — k6 has no
`depends_on` across compose files, so a dead backend shows up as failed
requests, not as a start error.

```bash
# target: postgres + redis + backend, WITHOUT Prometheus (it costs ~320 MiB
# on a 2 GiB box and would eat the margin you are trying to measure)
docker compose -f docker-compose.prod.yaml up -d postgres redis backend

# default load: 20 requests/second for 2 minutes, mixed workload
docker compose -f perf/docker-compose.perf.yaml run --rm k6

# heavier, named for later comparison
docker compose -f perf/docker-compose.perf.yaml run --rm \
  -e RATE=100 -e DURATION=2m -e TAG=find-break k6
```

Env knobs are performance only: `RATE` (total offered requests/second),
`DURATION`, `TAG` (result filename), `BASE_URL`.

Below ~20 rps the mix skews, because every scenario keeps at least 1 rps
(`attribution` at `RATE=10` is 10 %, not 5 %). Read shares from the `.meta.json`
when running that small; the numbers are still valid, the label is not.

## The workload is fixed in `load.js`, not selected by a flag

`RATE` is split across three scenarios, each its own `constant-arrival-rate`
executor:

| Scenario | Share | Endpoint | Measured tag |
|---|---|---|---|
| `poll` | 70 % | `GET /rates/latest` | `endpoint:poll` |
| `browse` | 25 % | `GET /rates/history?pageSize=10` | `endpoint:browse` |
| `attribution` | 5 % | `GET /rates/attribution` | `endpoint:attribution` |

`browse` uses `pageNo=0`, except every 10th iteration which asks for
`pageNo=500` (OFFSET 5000) and is tagged `page:deep`. Deterministic via
`__ITER`, so two runs are comparable.

Why no mode switch: an env flag that chooses the endpoint makes every result
file ambiguous — `run.json` cannot tell you what it measured, and a forgotten
flag silently produces a plausible number for the wrong thing. Old knobs
(`MODE`, `MIX`, `PAGENO`) now abort the run with an error instead of being
ignored.

## Read the numbers honestly

- `constant-arrival-rate`, not `vus`: closed-loop VUs stop offering load when
  the server slows down, hiding saturation. Here latency is the signal.
  `dropped_iterations > 0` means the generator itself could not keep up.
- Thresholds are the gate and are split per endpoint: `failed<1%`,
  `poll p95<100ms`, `browse p95<250ms`, `deep p95<400ms`,
  `attribution p95<150ms`. Exit code is non-zero on breach.
- The per-endpoint split is the useful part. A single aggregate p95 lets a
  cache regression hide: `/rates/latest` turning into a Postgres query stays
  well inside the history allowance.
- Latency alone still cannot prove the cache was used. With 100k rows a cache
  miss costs ~20 ms — under every sane poll threshold. So `setup`/`teardown`
  read `ratewatch_cache_lookups_total` from `/api/actuator/prometheus` and
  report the hit/miss delta for the run: one miss then N hits means the
  read-through path is alive. It is printed and stored, not asserted, because
  a cold start has legitimate misses.
- On a nearly empty `rate_history` the query is trivial, so the p95 is a
  lower bound. Backfill real rows before quoting a number
  (`perf/seed/seed-history.sql`).
- One run per JVM setting (`JAVA_TOOL_OPTIONS`, see the comments in
  `docker-compose.prod.yaml`), same `RATE`/`DURATION`, different `TAG`.

## Results

Each run writes two files, both gitignored:

- `perf/results/<TAG>.json` — the k6 summary (per-tag submetrics included,
  because thresholds reference those tags).
- `perf/results/<TAG>.meta.json` — what the run actually measured: rate,
  duration, scenario shares and their rps, deep-page rule, thresholds.
  This is the file to read when comparing two results months apart.

Current baseline and its open questions: [baseline-2026-12-24.md](baseline-2026-12-24.md).

Every run also prints one block:

```
cache: hit=169 miss=0 empty=0 hit_ratio=100.0%
rps=20.0 failed=0.00%
all      p95=  21ms p99=  25ms
poll     p95=   2ms p99=   4ms
browse   p95=  21ms p99=  25ms
  deep   p95=  22ms p99=  27ms
attr     p95=   1ms p99=   2ms
```

## Files

- `docker-compose.perf.yaml` — the sidecar. Joins the prod network as an
  external network; override with `PERF_NETWORK=<stack>_default` if the
  project is named differently.
- `load.js` — fixed workload, thresholds, summary writer.
- `seed/seed-history.sql` — deterministic backfill for `rate_history`.
- `results/` — created by the first run; must be writable by uid 12345
  (`chmod 777`), since k6 does not run as root.
