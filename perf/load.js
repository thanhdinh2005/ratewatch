// =============================================================================
// RateWatch — k6 workload profile for the production simulation
//
// This is a *measurement* tool, not a correctness test. It is not wired into
// CI on purpose (see .github/workflows/module-deploy.yml): a load run on a
// shared runner measures the runner's noisy neighbours, not your backend.
//
// Run it through the `perf` compose file:
//
//   docker compose -f perf/docker-compose.perf.yaml run --rm \
//     -e RATE=20 -e DURATION=2m -e TAG=baseline k6
//
// -----------------------------------------------------------------------------
// DESIGN: the WORKLOAD IS CODE, only the size of the load is env
//
// Only performance knobs come from the environment:
//
//   RATE       total requests/second offered across all endpoints (default 20)
//   DURATION   how long to offer it                                (default 2m)
//   TAG        name of the JSON summary                            (default "run")
//   BASE_URL   default http://backend:8081/api (the compose network)
//
// Which endpoints get hit, in what proportion, and how a history page is
// chosen are constants below. They are not env switches on purpose: a run
// that quietly measured /history while you believed it measured the mix is
// worse than no run at all, because the number still looks plausible.
//
// If you need a single endpoint in isolation, write a separate script for it.
// Do not add a `MODE=` back: it makes every result file ambiguous, and the
// result file cannot tell you what it measured afterwards.
// -----------------------------------------------------------------------------
import http from "k6/http";
import { Gauge } from "k6/metrics";

const BASE_URL = __ENV.BASE_URL || "http://backend:8081/api";
const RATE = Number(__ENV.RATE || 20);
const DURATION = __ENV.DURATION || "2m";
const TAG = __ENV.TAG || "run";

if (!Number.isFinite(RATE) || RATE <= 0) {
  throw new Error(`RATE must be a positive number, got "${__ENV.RATE}"`);
}

// Old knobs fail loudly instead of being ignored. `-e MIX=mixed` used to run
// 100% history without saying so; that is exactly the failure this guard
// prevents.
for (const stale of ["MODE", "MIX", "PAGENO"]) {
  if (__ENV[stale] !== undefined) {
    throw new Error(
      `${stale} was removed. The workload is fixed in perf/load.js; ` +
        `tune RATE, DURATION, TAG (and BASE_URL) only.`,
    );
  }
}

// -----------------------------------------------------------------------------
// The workload: shares of the offered request rate, not shares of VUs.
// One iteration = one request, so a scenario's rps is share * RATE.
//
// 70/25/5 is the shape of the app, not of the backend code: a dashboard polls
// /latest on a timer (most traffic), a human opens history now and then, and
// attribution renders once per page view. If the real frontend polls faster,
// change this table — that is a product fact, not a test parameter.
// -----------------------------------------------------------------------------
const WORKLOAD = [
  { endpoint: "poll", exec: "pollLatest", share: 0.7 },
  { endpoint: "browse", exec: "browseHistory", share: 0.25 },
  { endpoint: "attribution", exec: "readAttribution", share: 0.05 },
];

// Deep pagination: only every 10th browse iteration asks for page 500
// (LIMIT 10 OFFSET 5000). Deterministic via __ITER rather than Math.random(),
// so two runs are comparable. Deep pages are where a LIMIT stops being free:
// Postgres must walk 5000 index entries and buffer them before answering.
const DEEP_PAGE_EVERY = 10;
const DEEP_PAGE_NO = 500;
const PAGE_SIZE = 10;

// Little's law: VUs needed = rps x latency. At 14 rps and 5 ms that is 0.07
// VU, so pre-allocating one VU per rps (the naive choice) wastes ~2 MiB each
// against a 192 MiB generator cap and can OOM the client before the server is
// stressed. The ceiling is deliberately loose: on a 1 vCPU box a tail of
// 250 ms turns 14 rps into 3.5 VUs, and if even maxVUs is not enough k6
// reports dropped_iterations — itself the finding "the generator could not
// keep up", not a silent slowdown.
function scenarioFor(item) {
  const rate = Math.max(1, Math.round(RATE * item.share));
  return {
    executor: "constant-arrival-rate",
    rate,
    timeUnit: "1s",
    duration: DURATION,
    exec: item.exec,
    preAllocatedVUs: Math.max(5, Math.ceil(rate / 2)),
    maxVUs: Math.max(20, rate * 5),
    gracefulStop: "15s",
  };
}

export const options = {
  scenarios: Object.fromEntries(WORKLOAD.map((w) => [w.endpoint, scenarioFor(w)])),
  // Thresholds are the pass/fail line: a breach exits non-zero, so this file
  // can gate a future deployment without being edited.
  //
  // The per-endpoint split is the point of the refactor: /latest is cache-aside
  // and should never approach the Postgres path. A regression that silently
  // turns a cache hit into a query trips the poll threshold while the global
  // number still looks fine inside the browse allowance.
  thresholds: {
    http_req_failed: ["rate<0.01"],
    "http_req_duration{endpoint:poll}": ["p(95)<100", "p(99)<250"],
    "http_req_duration{endpoint:browse}": ["p(95)<250", "p(99)<600"],
    // Deep OFFSET is allowed to be slower, but staying under the same pass
    // line as page 0 is the expectation until the table gets much larger.
    "http_req_duration{endpoint:browse,page:deep}": ["p(95)<400"],
    "http_req_duration{endpoint:attribution}": ["p(95)<150"],
  },
  // p(99) is not in k6's default summary set, so without this the
  // handleSummary() below reads undefined and the JSON file is never written.
  summaryTrendStats: ["avg", "min", "med", "max", "p(90)", "p(95)", "p(99)"],
  // Bodies are a few KB (10 rows); small enough to keep. Setting this to true
  // would make r.json() unusable in any future check.
  discardResponseBodies: false,
};

// Status 200/4xx/5xx is measured by http_req_failed, not re-asserted here:
// a load generator that also validates shapes double-counts failures and
// hides the latency of the requests it rejects. Payload correctness belongs
// in backend integration tests.
export function pollLatest() {
  http.get(`${BASE_URL}/rates/latest`, { tags: { endpoint: "poll" } });
}

export function browseHistory() {
  const deep = __ITER % DEEP_PAGE_EVERY === 0;
  const pageNo = deep ? DEEP_PAGE_NO : 0;
  http.get(`${BASE_URL}/rates/history?pageSize=${PAGE_SIZE}&pageNo=${pageNo}`, {
    tags: { endpoint: "browse", page: deep ? "deep" : "first" },
  });
}

export function readAttribution() {
  http.get(`${BASE_URL}/rates/attribution`, { tags: { endpoint: "attribution" } });
}

// -----------------------------------------------------------------------------
// Server-side proof that /latest really used the cache.
//
// Latency alone cannot tell you this: with 100k rows a cache miss costs ~20 ms,
// which is still far below any sane poll threshold, so "cache silently
// disabled" would pass every latency gate. The cache counters can tell you:
// one miss followed by N hits means the read-through path is alive. This is a
// measurement, not a gate — a cold start legitimately has misses, and a
// threshold on a value sampled in teardown is fragile.
// -----------------------------------------------------------------------------
const ACTUATOR = `${BASE_URL}/actuator/prometheus`;
// Gauges, not a module variable: teardown and handleSummary do not reliably
// share JS state, but they do share the metric registry.
const cacheHitRatio = new Gauge("cache_hit_ratio");
const cacheHits = new Gauge("cache_hits");
const cacheMisses = new Gauge("cache_misses");

function cacheCounters() {
  const res = http.get(ACTUATOR, { tags: { probe: "cache" } });
  if (res.status !== 200) return null;
  const grab = (outcome) => {
    const m = res.body.match(
      new RegExp(`ratewatch_cache_lookups_total\\{outcome="${outcome}"\\}\\s+(\\d+(?:\\.\\d+)?)`),
    );
    return m ? Number(m[1]) : 0;
  };
  return { hit: grab("hit"), miss: grab("miss"), empty: grab("empty") };
}

export function setup() {
  return { cacheBefore: cacheCounters() };
}

export function teardown(data) {
  const before = data.cacheBefore;
  const after = cacheCounters();
  if (!before || !after) {
    console.log("cache: actuator unavailable, hit ratio not measured");
    return;
  }
  const hit = after.hit - before.hit;
  const miss = after.miss - before.miss;
  const empty = after.empty - before.empty;
  const total = hit + miss + empty;
  const ratio = total > 0 ? ((hit / total) * 100).toFixed(1) : "n/a";
  cacheHits.add(hit);
  cacheMisses.add(miss);
  if (total > 0) cacheHitRatio.add(hit / total);
  console.log(`cache: hit=${hit} miss=${miss} empty=${empty} hit_ratio=${ratio}%`);
}

function valueOf(metrics, key, stat) {
  const v = metrics[key]?.values?.[stat];
  return typeof v === "number" ? v : NaN;
}

function ms(v) {
  return Number.isNaN(v) ? "  n/a" : v.toFixed(0).padStart(4);
}

// k6's default summary goes to stdout only. Writing the machine-readable copy
// to /results lets you compare runs across JVM settings (see the
// JAVA_TOOL_OPTIONS experiments in docker-compose.prod.yaml) without
// re-running anything.
//
// The per-endpoint lines are printed for the same reason the thresholds are
// split: one aggregate p95 hides a slow cache path behind a fast history path.
export function handleSummary(data) {
  const m = data.metrics;
  const rows = [
    ["all", "http_req_duration"],
    ["poll", "http_req_duration{endpoint:poll}"],
    ["browse", "http_req_duration{endpoint:browse}"],
    ["  deep", "http_req_duration{endpoint:browse,page:deep}"],
    ["attr", "http_req_duration{endpoint:attribution}"],
  ];

  const failed = (valueOf(m, "http_req_failed", "rate") * 100).toFixed(2);
  let out = `rps=${valueOf(m, "http_reqs", "rate").toFixed(1)} failed=${failed}%\n`;
  for (const [label, key] of rows) {
    const p95 = valueOf(m, key, "p(95)");
    if (Number.isNaN(p95)) continue;
    out += `${label.padEnd(8)} p95=${ms(p95)}ms p99=${ms(valueOf(m, key, "p(99)"))}ms\n`;
  }
  console.log(out.trimEnd());

  // The JSON cannot say which workload produced it; this sidecar file can.
  // Two files, not one: the .json stays valid k6 summary for any future tool.
  const meta = {
    tag: TAG,
    baseUrl: BASE_URL,
    rate: RATE,
    duration: DURATION,
    scenarios: WORKLOAD.map((w) => ({
      endpoint: w.endpoint,
      share: w.share,
      rps: Math.max(1, Math.round(RATE * w.share)),
    })),
    deepPage: { every: DEEP_PAGE_EVERY, pageNo: DEEP_PAGE_NO, pageSize: PAGE_SIZE },
    thresholds: options.thresholds,
    // Null counts when the actuator was unreachable; the .json stays valid.
    cache: {
      hits: valueOf(m, "cache_hits", "value"),
      misses: valueOf(m, "cache_misses", "value"),
      hitRatio: valueOf(m, "cache_hit_ratio", "value"),
    },
    finishedAt: new Date().toISOString(),
  };

  return {
    [`/results/${TAG}.json`]: JSON.stringify(data, null, 2),
    [`/results/${TAG}.meta.json`]: JSON.stringify(meta, null, 2),
  };
}
