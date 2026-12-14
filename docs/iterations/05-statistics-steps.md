# Iteration 05 steps: statistics

> **Deferred.** Iteration 05 is built after the v1 release (ADR-012). Before starting, create the branch from the
> `main` of that time and recheck the class names below, because iteration 06 adds `get(key, loader)` first: its loads
> must count as misses.

This file breaks [05-statistics.md](05-statistics.md) into small steps. Each step is **one commit** on the
`iteration/05-stats` branch. Each one compiles, keeps the build green and teaches one idea. We stop after every
step to review it. The author makes the commits.

The design, the patterns and the definition of done live in the main iteration doc. This file is the order of work,
the exact files each step touches, and the answers to the open questions.

**Order:** the read model first (`CacheStats`), then the write side (`StatsCounter` and its two implementations), then
the wiring into `Cache`, `LocalCache`, `ConcurrentCache` and the builder. Every new type is finished and tested on its
own before a cache calls it, so when a count is wrong later, the bug is in the wiring, not in the counter.

| # | Step | New idea | Status |
|---|---|---|---|
| 0 | Housekeeping | Branch up to date with `main`; this plan written down | ☐ |
| 1 | `CacheStats` record | Immutable value object; derived values; hit rate with no requests | ☐ |
| 2 | `StatsCounter` + `disabled()` | ISP (writer separate from reader); Null Object | ☐ |
| 3 | `StatsCounter.concurrent()` on `LongAdder` | Thread-safe counting without a lock; `LongAdder` vs `AtomicLong` | ☐ |
| 4 | `Cache.stats()` on the interface | Growing an interface; every implementation answers it, the decorator under its lock | ☐ |
| 5 | Count hits and misses in `LocalCache` | DIP: the counter is injected; only reads count | ☐ |
| 6 | Count evictions | Size eviction and expiry both count; manual removal does not (ADR-014) | ☐ |
| 7 | `recordStats()` in the builder | Builder: opt-in feature, fresh counter per `build()` | ☐ |
| 8 | Exact counts under concurrency | Stress tests that check numbers, not only invariants | ☐ |
| 9 | Feature tour section 10 | Stats as a user sees them | ☐ |
| 10 | Docs and PR | Learning log, ADRs, README box, CLAUDE.md state | ☐ |

---

## Open questions (recommendations)

Each question has a recommendation. The author confirms or changes it before step 1, and this section is then renamed
"Open questions (answered)".

### Q1. Does an expired entry found by `get` count as an eviction?
It always counts as a **miss**: the caller asked and got nothing. The question is the eviction count.
- (a) Yes. Miss + eviction. "Eviction" then means "the cache dropped it on its own", whatever the reason. Caffeine
  counts expirations in `evictionCount` too.
- (b) No. Only size-based eviction counts. Expiry would need its own `expirationCount` to be visible at all.

**Recommendation: (a).** The number answers "how often did the cache throw away something I put in?", and a user
tuning `maximumSize` and `expireAfterWrite` wants both causes in it. Telling them apart is the job of the removal cause
in eviction listeners (iteration 09), not of a fourth counter now. `remove()` and `clear()` are **not** evictions:
the user asked for them. Recorded as ADR-014.

### Q2. Where do the new types live, and how visible are they?
The main doc says `StatsCounter` is package-private. That was written before ADR-009: `LocalCache` is in `cache`, and
the counter would be in `stats`, so `LocalCache` couldn't see a package-private interface.
- `stats/CacheStats`: **public API**, returned by `Cache.stats()`. It sits in `stats` the way `Ticker` sits in `expiry`.
- `stats/StatsCounter`: **public but not API**, like `EvictionPolicy` (ADR-009 consequence: cross-package means public).
- The two implementations: **package-private**, reachable only through the static factories `StatsCounter.disabled()`
  and `StatsCounter.concurrent()`.

**Recommendation: as above.** The static factories keep the implementations hidden even without JPMS, so the only
new public names are the interface and the record. No ADR needed; mention it in the PR.

### Q3. Does `ConcurrentCache.stats()` take the lock?
`LongAdder.sum()` is safe to call without a lock, but it is not an atomic snapshot: while other threads count, the
three sums are read at slightly different moments, so `hitCount + missCount` may not match any real moment.
- (a) Take the lock, like every other method. The snapshot is exact: no operation is half-counted.
- (b) No lock. Never blocks the cache, but the snapshot can be slightly torn.

**Recommendation: (a).** It's consistent with the rest of the decorator (one rule: "every call takes the lock"), the
existing "every operation waits" test covers it for free, and "snapshot" should mean a real snapshot. Revisit in
iteration 11, when segments make a global lock impossible anyway.

### Q4. Why `LongAdder` if every increment already happens under `ConcurrentCache`'s lock?
Honest answer: today, a plain `long` field would also give exact counts, because `LocalCache` is only ever called
under one lock. We still use `LongAdder` because:
- The counter must be correct **on its own**. It doesn't know it sits behind a lock, and its own test (step 3) calls
  it from many threads with no lock at all.
- Segmented locking (iteration 11) will have several locks sharing one counter. That's the case `LongAdder` is built for.

**Recommendation: `LongAdder`, as the main doc says.** Write the "a plain `long` loses updates" experiment from step 3
into the learning log.

### Q5. Does `clear()` reset the stats?
**Recommendation: no.** Stats count the cache's lifetime, as in Caffeine. Clearing the data is not clearing the
history. Someone who wants "stats since X" takes a snapshot at X and uses `minus` later.

### Q6. What does `minus` do if the result would be negative?
That happens only when the snapshots are passed the wrong way round (or come from different caches).
**Recommendation: clamp each count at zero**, as Caffeine does, so `CacheStats` never holds a negative count.
The compact constructor rejects negatives anyway, so clamping keeps `minus` from throwing.

---

## Step 0: housekeeping

- `iteration/05-stats` is created from `main` after PR #14 (iteration 04) is merged.
- This plan is written down, the open questions are answered, and step 0 is ticked.

---

## Step 1: `CacheStats`, the read model

**Files**
- **New** `stats/CacheStats.java` (new package):

```java
public record CacheStats(long hitCount, long missCount, long evictionCount) {

	private static final CacheStats EMPTY = new CacheStats(0, 0, 0);

	public CacheStats {
		// reject any negative count with IllegalArgumentException
	}

	public static CacheStats empty() {
		return EMPTY;
	}

	public long requestCount() {
		return hitCount + missCount;
	}

	/** 1.0 when there were no requests: an unused cache has not missed yet. */
	public double hitRate() {
		long requests = requestCount();
		return requests == 0 ? 1.0 : (double) hitCount / requests;
	}

	/** The counts since {@code earlier} was taken. Each count is clamped at zero. */
	public CacheStats minus(CacheStats earlier) {
		return new CacheStats(
				Math.max(0, hitCount - earlier.hitCount),
				Math.max(0, missCount - earlier.missCount),
				Math.max(0, evictionCount - earlier.evictionCount));
	}

}
```

- **New** `stats/CacheStatsTest.java`.

| Test | Proves |
|---|---|
| `requestCount()` is hits + misses | the derived value |
| `hitRate()` of 3 hits, 1 miss is 0.75 | the formula |
| `hitRate()` of `empty()` is 1.0 | the convention (DoD), and no division by zero (no `NaN`) |
| `hitRate()` with only misses is 0.0 | the other edge |
| `minus` of an earlier snapshot gives the interval | "stats over the last minute" |
| `minus` the wrong way round gives zeros, not negatives | Q6 |
| negative counts are rejected | the record's invariant |
| `minus(null)` throws NPE | ADR-002 style |
| two records with the same counts are equal | records get `equals` for free; handy in tests |

**Why**
- **Immutable value object.** A snapshot can be logged, passed to another thread or sent to metrics (iteration 14)
  without anyone changing it underneath the reader. A live view (an object whose getters read the adders) would
  return different numbers from one line to the next.
- **Derived, not stored.** `hitRate()` and `requestCount()` are computed from the three counts, so they can't
  disagree with them.
- **Why 1.0 and not 0.0 or `NaN`?** `NaN` poisons every average and alert it touches. 0.0 would fire a "hit rate
  too low" alert on a cache that hasn't been used yet. 1.0 says "nothing has gone wrong so far". Caffeine and Guava
  agree, so dashboards built for them read hotshelf the same way.

**Commit:** `Iteration 05 step 1: CacheStats snapshot record`

---

## Step 2: `StatsCounter` and the disabled counter

**Files**
- **New** `stats/StatsCounter.java`:

```java
/**
 * Records cache events. Not API: caches write to it, users read {@link CacheStats}.
 * Implementations must be safe to call from several threads.
 */
public interface StatsCounter {

	void recordHit();

	void recordMiss();

	void recordEviction();

	CacheStats snapshot();

	/** A counter that records nothing. Every call returns the same instance. */
	static StatsCounter disabled() {
		return DisabledStatsCounter.INSTANCE;
	}

}
```

- **New** `stats/DisabledStatsCounter.java`, package-private:

```java
enum DisabledStatsCounter implements StatsCounter {

	INSTANCE;

	@Override
	public void recordHit() {
	}

	// recordMiss and recordEviction: also empty

	@Override
	public CacheStats snapshot() {
		return CacheStats.empty();
	}

}
```

- **New** `stats/StatsCounterTest.java` (the disabled part for now): after many `record*` calls the snapshot is
  `isSameAs(CacheStats.empty())`; `disabled()` returns the same instance every time.

**Why**
- **Null Object.** `LocalCache` will always call `statsCounter.recordHit()`. There is no `if (recordStats)` and no
  `if (statsCounter != null)` anywhere. "Stats off" is a choice made once in the builder, not a branch in every method.
  It's the same move as `NoEvictionPolicy` in iteration 02.
- **ISP.** The cache only needs to *write* events; users only need to *read* numbers. Two types, so neither side sees
  methods it has no use for. Users never see `recordHit()`.
- **No allocation per operation (DoD).** The disabled counter is a singleton `enum` with empty methods, and its
  snapshot is the shared `EMPTY` constant. Nothing is created on `get`, `put`, or `stats()`. The `isSameAs` assertions
  are how the test proves it: a new object would fail them. A single-element `enum` is the simplest safe singleton in
  Java (no lazy init, serialization-safe). Caffeine's `DisabledStatsCounter` is an enum for the same reason.
- **Rejected: `Optional<StatsCounter>` or `null`.** Both move the "is it on?" check into every call site.

**Commit:** `Iteration 05 step 2: StatsCounter with a Null Object for disabled stats`

---

## Step 3: the real counter on `LongAdder`

**Files**
- **New** `stats/ConcurrentStatsCounter.java`, package-private:

```java
final class ConcurrentStatsCounter implements StatsCounter {

	private final LongAdder hits = new LongAdder();
	private final LongAdder misses = new LongAdder();
	private final LongAdder evictions = new LongAdder();

	@Override
	public void recordHit() {
		hits.increment();
	}

	// recordMiss and recordEviction: the same shape

	@Override
	public CacheStats snapshot() {
		return new CacheStats(hits.sum(), misses.sum(), evictions.sum());
	}

}
```

- **Changed** `stats/StatsCounter.java`: `static StatsCounter concurrent()` returns `new ConcurrentStatsCounter()`.
  A new instance each time: two caches must never share one counter.
- **Changed** `stats/StatsCounterTest.java`:
  - each `record*` moves only its own count
  - two `concurrent()` calls return independent counters
  - **8 threads × 100,000 `recordHit()` with no lock** (start latch, as in `ConcurrentCacheStressTest`) →
    `hitCount` is exactly 800,000.

**Why**
- **`LongAdder` over `AtomicLong`.** An `AtomicLong` is one memory location; under contention every thread retries
  its compare-and-swap on the same cache line. A `LongAdder` gives contended threads their own cell and adds the cells
  up in `sum()`. Writes get cheaper, reads (`sum()`) get a little more expensive. A cache counts on every `get` and
  reads the stats rarely, which is exactly that trade.
- **Why the lock-free test matters (Q4).** Try it: replace one adder with a plain `long hits; hits++`. The 8-thread
  test loses updates (`++` is read, add, write: three steps another thread can get between). It's the same
  check-then-act family as the iteration 04 race, at the level of a single field. Put the result in the learning log,
  then revert.
- **Static factory.** Callers say `StatsCounter.concurrent()`, not `new ConcurrentStatsCounter()`, so the class stays
  package-private and can be replaced later (Q2).

**Commit:** `Iteration 05 step 3: LongAdder-based StatsCounter`

---

## Step 4: `Cache.stats()`

**Files**
- **Changed** `Cache.java`:

```java
/**
 * Returns a snapshot of this cache's statistics. All counts are zero unless the cache was built with
 * {@link HotshelfBuilder#recordStats()}. Only reads ({@link #get}) count as hits or misses.
 */
CacheStats stats();
```

- **Changed** `cache/LocalCache.java`: a field `private final StatsCounter statsCounter = StatsCounter.disabled();`
  (made injectable in step 5) and `stats()` returns `statsCounter.snapshot()`.
- **Changed** `cache/ConcurrentCache.java`: `stats()` delegates under the lock, like `size()` (Q3). Update the field
  comment: the lock guards the delegate "including everything it owns: the map, the eviction policy and the stats counter".
- **Changed** `CacheContractTest.java`, new section `// --- stats ---`:
  - `statsAreNeverNull`
  - `writesAreNotReads`: `put`, overwrite `put`, `remove`, `remove` of a missing key and `clear`, then
    `stats().requestCount()` is 0. (With stats off this passes trivially; step 5 adds a recording subclass where it
    really bites.)
- **Changed** `cache/ConcurrentCacheTest.java`: add `STATS(Cache::stats)` to the `Operation` enum, so
  `everyOperationWaitsForAPutInProgress` proves `stats()` takes the lock too.

**Why**
- **Program to an interface / LSP.** Users hold a `Cache`, so `stats()` has to be on `Cache`. Every implementation
  (`LocalCache`, `ConcurrentCache`, and the Spring adapter and L2 cache later) inherits the contract test, so they
  all keep the "only reads count" promise.
- **Not a `default` method.** A `default` returning `CacheStats.empty()` would let a new implementation forget stats
  and silently report zeros. Abstract means the compiler reminds you. There are only two implementations to update.
- **Decorator.** `ConcurrentCache` adds nothing to stats except the lock, which is exactly its job.

**Commit:** `Iteration 05 step 4: Cache.stats() on the interface`

---

## Step 5: count hits and misses in `LocalCache`

**Files**
- **Changed** `cache/LocalCache.java`:
  - The full constructor becomes `(maximumSize, policy, ttlNanos, ticker, statsCounter)` and rejects a null counter.
    The other constructors pass `StatsCounter.disabled()`, so no caller changes.
  - No lock comment needed in `LocalCache`: it has no locks. The counter is thread-safe by itself (step 3), and
    `ConcurrentCache`'s comment already says its lock covers everything the delegate owns.
  - `get`, three exits, three calls:

```java
CacheEntry<V> entry = entries.get(key);
if (entry == null) {
	statsCounter.recordMiss();
	return Optional.empty();
}
if (ttlNanos != NO_TTL && isExpired(entry, ticker.read())) {
	entries.remove(key);
	policy.recordRemoval(key);
	statsCounter.recordMiss();
	return Optional.empty();
}
policy.recordAccess(key);
statsCounter.recordHit();
return Optional.of(entry.value());
```

  - `put`, `remove`, `clear` and `size` **don't** touch the counter. In particular the overwrite branch of `put`
    calls `policy.recordAccess(key)`, which makes it tempting to call `recordHit()` there too. Don't: that is the
    "puts are not reads" pitfall.
- **New** `cache/StatsLocalCacheTest.java`, using `StatsCounter.concurrent()`, `FakeTicker` and `InsertionOrderPolicy`:

| Test | Proves |
|---|---|
| `get` of a present key → 1 hit, 0 misses | hit path |
| `get` of a missing key → 0 hits, 1 miss | miss path |
| `get` after `remove` → miss | removal doesn't leave a ghost hit |
| expired `get` (advance by the TTL) → miss, not hit | expiry path (DoD: "including expiry with `FakeTicker`") |
| `get` at `ttl - 1ns` → hit | the boundary from iteration 03 also holds for stats |
| `put`, overwrite `put`, `remove`, `clear` → `requestCount()` 0 | the pitfall, stated directly |
| a cache built with `disabled()` → `stats()` is `isSameAs(CacheStats.empty())` after many gets | DoD: zeros, no per-op allocation |

- **New** `cache/RecordingLocalCacheContractTest.java`: like `BoundedLocalCacheContractTest`, it runs the whole
  contract against `new LocalCache<>(100, new InsertionOrderPolicy<>(), LocalCache.NO_TTL, Ticker.system(), StatsCounter.concurrent())`.
  Now `writesAreNotReads` from step 4 checks real counts.

**Why**
- **DIP + constructor injection.** `LocalCache` depends on the `StatsCounter` interface and gets it from outside.
  Tests pass a real counter and read it back. Production passes whichever one the builder picked. `LocalCache` never
  knows whether stats are on.
- **Information expert.** Only `LocalCache` knows *why* `get` returned empty (absent or expired), so the counting
  happens there, not in the decorator. `ConcurrentCache` couldn't tell an expired miss from a plain one.

**Commit:** `Iteration 05 step 5: LocalCache counts hits and misses`

---

## Step 6: count evictions

**Files**
- **Changed** `cache/LocalCache.java`:
  - `evictOne()` calls `statsCounter.recordEviction()` after removing the victim from the map and the policy.
  - The expired branch of `get` also calls `statsCounter.recordEviction()` (Q1).
  - `remove` and `clear` still don't count: the user asked for them.
  - Class Javadoc: one sentence on what counts as an eviction.
- **Changed** `cache/StatsLocalCacheTest.java`:

| Test | Proves |
|---|---|
| `maximumSize(2)`, put a, b, c → 1 eviction | size eviction |
| overwrite on a full cache → 0 evictions | overwriting never evicts (iteration 02), so it never counts |
| put a, advance past the TTL, `get(a)` → 1 miss **and** 1 eviction | Q1, the expiry decision |
| expired entry that is never read → 0 evictions | lazy expiry: nothing happens until a read finds it |
| `remove(a)` and `clear()` → 0 evictions | manual removal is not eviction |
| `clear()` keeps earlier counts | Q5 |

**Why**
- **One place per event.** Every size eviction goes through `evictOne()`, and every expiry through the one branch in
  `get`. Two calls cover every eviction, which is why iteration 02 and 03 kept those paths in one place each.
- **"Expired but never read" counts zero.** It surprises people, so it has a test. The eviction count with lazy expiry
  means "evictions the cache has *noticed*". The sweeper (iteration 10) will make it notice sooner.
- **ADR-014.** Write it in this step, while the reasoning is fresh: expiry on read = miss + eviction;
  `remove` / `clear` = neither.

**Commit:** `Iteration 05 step 6: LocalCache counts evictions, including expiry`

---

## Step 7: `recordStats()` in the builder

**Files**
- **Changed** `HotshelfBuilder.java`:
  - Field `private boolean recordStats;` and `public HotshelfBuilder<K, V> recordStats()`, which sets it and returns `this`.
  - `buildLocalCache()` passes `recordStats ? StatsCounter.concurrent() : StatsCounter.disabled()` on both paths
    (bounded and unbounded). The counter is created **inside `build()`**, never stored in a field: the builder is
    reusable, and two caches from one builder must not share a counter.
  - Class Javadoc: stats are off unless `recordStats()` is called.
- **Changed** `HotshelfBuilderTest.java`:
  - without `recordStats()`, gets on a cache leave `stats()` equal to `CacheStats.empty()`
  - with it: put a, get a, get b → 1 hit, 1 miss, `hitRate()` 0.5
  - with `maximumSize(1)`: put a, put b → 1 eviction
  - with `expireAfterWrite` and a `FakeTicker`: expired get → 1 miss, 1 eviction
  - two caches from one builder with `recordStats()` count independently
- **Changed** `HotshelfTest.java`: a `@Nested` `Recording` class that runs the contract on a builder cache with
  `recordStats()`, next to the existing `Bounded` one.

**Why**
- **Builder.** One more optional setting. Opt-in because counting costs a little on every `get` (the main doc's
  "why opt-in"), and most caches never have their stats read.
- **No argument (`recordStats()`, not `recordStats(boolean)`).** Same as Caffeine. A boolean parameter invites
  `recordStats(false)`, which only spells out the default.
- **Null Object pays off here.** The whole "on or off" decision is one ternary in one place. `LocalCache` didn't change.

**Commit:** `Iteration 05 step 7: recordStats() in the builder`

---

## Step 8: exact counts under concurrency

**Files**
- **Changed** `cache/ConcurrentCacheStressTest.java`, two new tests that reuse `runTogether`:
  - `hitAndMissCountsAreExact`: an unbounded builder cache with `recordStats()`. Before the threads start, put keys
    `0 .. 99`. Each thread then does `OPERATIONS` gets of `i % 200`. Exactly half are hits:
    `hitCount == missCount == THREADS * OPERATIONS / 2`.
  - `evictionCountIsExact`: `maximumSize(MAXIMUM_SIZE)` with `recordStats()`. Each thread puts its own distinct keys
    (as in `noWriteIsLostInACacheFromTheBuilder`). Afterwards `evictionCount == THREADS * OPERATIONS - MAXIMUM_SIZE`
    and `requestCount() == 0`.
- Optionally, in `mapAndPolicyStayInSync`: each thread counts its own `get` calls in a local variable, and at the end
  `stats().requestCount()` equals their sum. That checks the random mixed workload, including expiry.

**Why**
- **Numbers, not just invariants.** The iteration 04 stress test checks "size never exceeds the limit". With stats we
  can check exact totals, because each total is decided by the workload, not by the interleaving. The workloads are
  chosen so that's true: no TTL and no eviction in the hit/miss test, distinct keys in the eviction test.
- **Proves the DoD line** "counts are exact under the concurrent stress test from iteration 04".

**Commit:** `Iteration 05 step 8: exact stats under concurrent load`

---

## Step 9: feature tour section 10

**Files**
- **Changed** `usage/FeatureTourTest.java`:
  - New `@Nested` `@DisplayName("10. Measuring a cache: stats")`:
    - stats are off by default, so `stats()` is all zeros
    - `recordStats()`: a read-through loop over a small "product" workload, then print and assert `hitRate()`
    - a full cache counts evictions; an expired read counts a miss and an eviction
    - `minus`: snapshot, more traffic, snapshot, the difference is "the last interval"
    - `put` is not a read
  - Class Javadoc: remove "stats (05)" from "Not covered yet", and add `LocalCache.get` (three exits, three counter
    calls) and `ConcurrentStatsCounter.recordHit` to the breakpoint list.

**Why**
- The tour is how the library looks from outside: only `Hotshelf`, `Cache` and `CacheStats`, never `StatsCounter`.
  If the section is awkward to write, the API is awkward to use.

**Commit:** `Iteration 05 step 9: feature tour section on stats`

---

## Step 10: docs and PR

- [05-statistics.md](05-statistics.md): tick the definition-of-done boxes; note the Q2 change (`StatsCounter` is
  public, not package-private, because of ADR-009); add a "Later" list.
- This file: tick the status table; rename "Open questions (recommendations)" to "(answered)".
- `docs/decisions.md`:
  - **ADR-014:** an expired entry found on read counts as a miss and an eviction; `remove` and `clear` count as neither (Q1).
  - **ADR-015:** `hitRate()` is 1.0 when there have been no requests (DoD: "Document it"). Rejected: 0.0 (false
    alarms on an idle cache) and `NaN` (poisons averages).
- `docs/design-principles.md`: the DI row already lists `LocalCache(policy, ticker, stats)`; check that the Null Object
  and value object rows match the final names.
- `README.md`: tick the **Stats** box.
- `CLAUDE.md` "Current state": iteration 05; mention `Cache.stats()`, `CacheStats`, `recordStats()` and the `stats`
  package (with `StatsCounter.disabled()` / `concurrent()`), and add `stats` to the package list under "Code conventions".
- Learning log: written by the author. Suggested notes: the plain-`long` experiment from step 3; why 1.0 for an
  unused cache; "expired but never read" counting zero evictions.
- PR description: Null Object, immutable value object, ISP, DIP, Decorator; rejected alternatives (`null` / `Optional`
  counter, `AtomicLong`, a live view instead of a snapshot, a `default` method on `Cache`, `recordStats(boolean)`).

**Commit:** `Iteration 05: docs and learning log`

---

## Things that are out of scope (and where they go)
- Load success, failure and load time: iteration 06, if `get(key, loader)` makes them useful.
- A separate expiration count, and *why* each entry left: removal causes with eviction listeners (iteration 09).
- Counting expired entries nobody reads: the background sweeper (iteration 10).
- A lock-free `stats()` read: iteration 11, when segments replace the single lock (Q3).
- Exposing `CacheStats` as Micrometer meters: iteration 14. A snapshot record is what makes that adapter simple.
