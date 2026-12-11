# Iteration 05: Statistics

## Goal
Optionally record hits, misses and evictions, and expose them as a consistent snapshot.

```java
Cache<String, User> users = Hotshelf.<String, User>builder().maximumSize(1_000).recordStats().build();
CacheStats s = users.stats();   // hitCount, missCount, hitRate(), evictionCount
```

## Concepts you'll learn
- **Hit rate** = hits / (hits + misses): the single most important number for judging a cache. A cache with a 5% hit rate is
  mostly overhead.
- Why stats are **opt-in**: counting costs a little on every operation.
- Snapshot vs live view: why `stats()` returns an immutable copy.

## Scope
**In**
- A new `stats` package (ADR-009: one package per concern).
- `CacheStats` public `record (long hitCount, long missCount, long evictionCount)` with derived `hitRate()`,
  `requestCount()` and `minus(other)` for "stats over an interval".
- `StatsCounter` interface, `public` because `LocalCache` uses it from another package: `recordHit()`, `recordMiss()`, `recordEviction()`, `snapshot()`.
- `StatsCounter.concurrent()` (a package-private `ConcurrentStatsCounter` using `LongAdder`) and `StatsCounter.disabled()`,
  which does nothing and returns zeros.
- `Cache.stats()` added to the interface.
- Builder: `recordStats()`.

**Out**
- Load success, failure and timing stats (added in iteration 06 if useful).
- Micrometer (iteration 14).

## Design

| Decision | Pattern / principle | Why |
|---|---|---|
| `StatsCounter.disabled()` instead of `null` | **Null Object** | The cache always calls `stats.recordHit()`, with no `if (recordStats)` branches anywhere. Turning stats off is a builder choice, not a code path. |
| `StatsCounter` injected into `LocalCache` | **DIP** | Tests can pass a counter and assert on it directly |
| `CacheStats` is a `record` | **Immutable value object** | Safe to hand to any thread, log, or send to metrics. It can't change underneath the reader. |
| Writer interface (`StatsCounter`) separate from the read model (`CacheStats`) | **ISP** | The cache only writes; users only read. |
| `LongAdder` over `AtomicLong` | Performance | Under contention, `LongAdder` spreads increments across cells. It's a nice JDK detail to learn. See the note below on when it pays off. |

**Where counts happen:** `LocalCache` knows whether a lookup was a hit or a miss and when it evicted, so it calls the counter.
An expired entry found on `get` counts as a **miss and an eviction** (ADR-012).

| Event | Hit | Miss | Eviction |
|---|---|---|---|
| `get` finds a live entry | +1 | | |
| `get` finds nothing | | +1 | |
| `get` finds an expired entry | | +1 | +1 |
| `put` of a new key on a full cache | | | +1 |
| `put` on an existing key, `remove`, `clear`, `size` | | | |

**Rejected:** a `StatsCache` decorator, like `ConcurrentCache`. From the outside, an expired entry and a missing key
both look like an empty `Optional`, and an eviction inside `put` can't be seen at all. Only `LocalCache` knows what
happened, so it has to report it. A decorator fits when the extra behaviour needs nothing from the inside.

**Does `LongAdder` pay off today?** Not yet. `ConcurrentCache` calls `LocalCache` under one lock, so only one thread
counts at a time and a plain `long` would be correct too. It pays off once counting happens without one shared lock:
segments sharing a counter (iteration 11). Until then it costs little and keeps `StatsCounter` safe on its own.

**Why `stats()` takes the lock:** the three adders are read one after another. Without the lock, another thread could
count something between those reads, and the snapshot would mix two moments.

## Definition of done
- [x] Hit, miss and eviction counts are correct in unit tests, including expiry scenarios using `FakeTicker`.
- [x] `hitRate()` is 1.0 when there are no requests (Caffeine's convention, which avoids divide-by-zero). Document it.
- [x] Stats disabled → `stats()` returns all zeros, and no counter allocations happen per operation.
- [x] Counts are exact under concurrency (`ConcurrentCacheStressTest.statsAreExact`).

## Pitfalls
- Counting a `put` as a hit or miss. Only reads count.
- Reading a hit rate of 1.0 as "perfect" when there were no reads. Check `requestCount()` too.
- Reading a high `evictionCount` as "the cache is too small". With a TTL set, some of those are expirations (ADR-012).

## Learning log
- **Evictions can be checked without counting them.** In the stress test every key is put once and never removed by the
  caller, so `evictions = puts - size()`. An invariant like that gives an exact answer even when the interleaving is random.
- **All-time numbers hide what is happening now.** The cold start stays in the totals forever. `later.minus(earlier)` gives
  the hit rate for just one interval.

*(author: add your own notes)*
