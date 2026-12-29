-- =============================================================================
-- RateWatch — deterministic history seed for load tests
--
-- The point is not "many rows", it is *a query that cannot be answered from a
-- 2-row table*. `GET /rates/history` runs COUNT(*) plus ORDER BY fetched_at
-- DESC LIMIT 10; with 100k rows the planner has to choose an index path, and
-- the offset cost becomes visible.
--
-- Run it against the production simulation only (never against the homelab):
--
--   docker exec -i prod-postgres psql -U app -d ratewatch_java_db \
--     -v rows=100000 < perf/seed/seed-history.sql
--
-- Values are deterministic (not random()) so two seeds produce the same table
-- and two k6 runs are comparable. `fetched_at` is unique, one row per minute,
-- so 100k rows span ~69 days of history.
--
-- Reset (this table is simulation data only):
--   docker exec -i prod-postgres psql -U app -d ratewatch_java_db \
--     -c 'truncate rate_history'
-- =============================================================================
\set ON_ERROR_STOP on

insert into rate_history (usd_to_vnd, eur_to_vnd, fetched_at)
select
    26000 + (g % 500) * 0.1,          -- 26000.0 .. 26049.9, 4-decimal scale
    27500 + (g % 400) * 0.1,          -- 27500.0 .. 27539.9
    now() - (g || ' minutes')::interval
from generate_series(1, :rows) g
on conflict (fetched_at) do nothing;

-- Without ANALYZE the planner still believes the table has 2 rows right after
-- the insert, and may pick a sequential scan for a query that has a perfectly
-- good index. The first k6 run would then measure the planner, not the index.
analyze rate_history;

select count(*) as rows,
       min(fetched_at) as oldest,
       max(fetched_at) as newest
from rate_history;
