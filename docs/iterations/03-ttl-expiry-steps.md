# Iteration 03 steps: TTL expiry

This file breaks [03-ttl-expiry.md](03-ttl-expiry.md) into small steps. Each step is **one commit** on the
`iteration/03-ttl-expiry` branch. Each one compiles, keeps the build green and teaches one idea. We stop after every
step to review it. The author makes the commits.

The design, the patterns and the definition of done live in the main iteration doc. This file is the order of work,
the exact files each step touches, and the answers to the open questions.

**Order:** time first (`Ticker`), then a pure refactor that stores entries with a timestamp but never expires them,
then the expiry rule, then the builder. Expiry arrives only when the tests can already control time.

| # | Step | New idea | Status |
|---|---|---|---|
| 0 | Housekeeping | Branch up to date with `main`; this plan written down | ☑ |
| 1 | `Ticker` + `FakeTicker` | DIP: depend on "a source of time", not on the system clock | ☑ |
| 2 | `CacheEntry` record in `LocalCache` | Refactor under a green build: change the shape, not the behaviour | ☑ |
| 3 | Lazy expiry in `get` | Expired = miss; overflow-safe `nanoTime` comparison | ☑ |
| 4 | `expireAfterWrite(Duration)` in the builder | Builder validation; `Duration` to nanos | ☑ |
| 5 | Docs and PR | Learning log, ADRs, README box, CLAUDE.md state | ☐ |

---

## Open questions (answered)

The author took the recommendation on every question.

### Q1. What does `size()` return while expired entries are still stored?
Lazy expiry means an expired entry stays in the map until someone reads it.
- (a) Count them. O(1). The number can be higher than the number of live entries. Caffeine does this and names
  its method `estimatedSize()` to say so.
- (b) Scan and purge first. Exact, but `size()` becomes O(n), and a read-looking method mutates the cache.

**Answer: (a).** Documented in the `Cache.size()` Javadoc and an ADR. Exactness belongs to the active sweeper in iteration 10.

### Q2. Should `ticker(Ticker)` on the builder be public?
- (a) Package-private. Only tests in the root package can use it. The public API stays small.
- (b) Public, like Caffeine's `Caffeine.ticker(...)`. Users can test *their own* code that uses a hotshelf cache
  without sleeping.

**Answer: (b) public.** The argument for "testable time" applies to our users too, not only to us. The cost is one more
public method we must keep stable.

### Q3. Where does the "is it expired?" rule live?
- (a) In `LocalCache`: two fields (`ttlNanos`, `ticker`) and one private `isExpired(entry, now)` (SRP within the class).
- (b) A separate `Expiry` Strategy with a Null Object `NeverExpire`, mirroring `EvictionPolicy` / `NoEvictionPolicy`.

**Answer: (a) now.** There is only one expiry rule, so a Strategy would be an interface with one real implementation
(YAGNI). When `expireAfterAccess` arrives, that's the second rule and the right moment to extract (b).

### Q4. What happens with a huge TTL, like `Duration.ofDays(365 * 1000)`?
`Duration.toNanos()` throws `ArithmeticException` above about 292 years, because the nanos don't fit in a `long`.
- (a) Reject it with `IllegalArgumentException` in the builder.
- (b) Clamp it to `Long.MAX_VALUE` nanos, which in practice means "never expires". Caffeine does this.

**Answer: (b) clamp.** Someone writing "1000 years" means "basically forever", not "crash".

### Q5. Is `expireAfterWrite` allowed without `maximumSize`?
**Answer: yes.** TTL and size are independent limits. Trade-off: with lazy expiry, an unbounded cache with TTL can
still grow forever if expired keys are never read again. The sweeper in iteration 10 fixes that.

### Q6. Where do the loose ends of iteration 02 go?
Still open: README roadmap boxes for 01 and 02, the definition-of-done boxes in `02-lru-eviction.md`, its learning
log, and step 8 of `02-lru-eviction-steps.md`.

**Answer: a separate `docs/02-wrap-up` branch and small PR**, so the 03 diff stays about TTL only. Not part of this plan.

---

## Step 0: housekeeping

- PR #12 (feature tour) is merged. `iteration/03-ttl-expiry` is fast-forwarded to `main`.
- The uncommitted feature tour section 8 ("Time is a dependency: the Ticker") moved onto this branch, because it is
  TTL groundwork. It goes into the first commit on this branch.
- This plan is written down, and steps 0 and 1 are ticked.

---

## Step 1: `Ticker` and `FakeTicker` (done)

**Write**
- `expiry/Ticker` (new package): `long read()` returning nanoseconds from an arbitrary origin, and a static
  `Ticker.system()` that returns `System::nanoTime`.
- `src/test/.../expiry/FakeTicker`: starts at 0, `advance(Duration)`, `read()` returns the current value.

**Why**
- **DIP.** `LocalCache` will ask "what time is it?" through an interface. The real clock is a detail plugged in at
  build time. Tests plug in a fake one and move time by hand, so a "10 minute TTL" test runs in microseconds.
- **`nanoTime`, not `currentTimeMillis`** (ADR-004). Wall-clock time can jump backwards (NTP, someone changing the
  clock). `nanoTime` only moves forward, but its absolute value means nothing, so only *differences* are compared.

**Test:** `FakeTickerTest`.

---

## Step 2: store the write time with each value (pure refactor, done)

**Files**
- **New** `cache/CacheEntry.java`: package-private `record CacheEntry<V>(V value, long writeTimeNanos)`. It rejects a
  null value.
- **Changed** `cache/LocalCache.java`:
  - `Map<K, V>` becomes `Map<K, CacheEntry<V>>`.
  - New field `private final Ticker ticker`.
  - New "full" constructor `(maximumSize, policy, ticker)`. The two existing constructors delegate to it with
    `Ticker.system()`, so no caller changes.
  - `put` stores `new CacheEntry<>(value, ticker.read())` on both paths (overwrite and insert).
  - `get` unwraps `entry.value()`.
  - `remove`, `clear`, `size` and `evictOne` work on keys and don't change.

**Why**
- **Immutable value object.** Overwriting a key creates a new entry with a new write time. Nothing is modified in
  place, so "reset the TTL on overwrite" is automatic, not something to remember.
- **Refactor under a green build.** Shape and behaviour change in separate commits. If a test breaks here, it's the
  refactor's fault, not the expiry logic's.

**Test:** none added. The whole existing suite passes **unchanged**. That is the proof the behaviour didn't change.

**Commit:** `Iteration 03 step 2: store entries with their write time`

---

## Step 3: lazy expiry on `get` (done)

**Files**
- **Changed** `cache/LocalCache.java`:
  - `static final long NO_TTL = Long.MAX_VALUE` and a field `private final long ttlNanos`.
  - The full constructor becomes `(maximumSize, policy, ttlNanos, ticker)` and rejects `ttlNanos <= 0`. The other
    constructors pass `NO_TTL`.
  - `private boolean isExpired(CacheEntry<V> entry, long now)`: `now - entry.writeTimeNanos() >= ttlNanos`.
  - `get`:
    1. no entry: return empty
    2. TTL set and the entry is expired: remove it from the map, call `policy.recordRemoval(key)`, return empty
    3. otherwise: `policy.recordAccess(key)` and return the value
  - With no TTL, `get` doesn't read the ticker at all (no overhead beyond storing the timestamp).
- **Changed** `Cache.java`: `size()` Javadoc says it may count expired entries that haven't been removed yet (Q1).
- **New** `cache/ExpiringLocalCacheTest.java`, using `FakeTicker` and `InsertionOrderPolicy`:

| Test | Proves |
|---|---|
| present at `ttl - 1ns` | the boundary just before expiry |
| absent at exactly `ttl` | `>=`, not `>` |
| overwrite resets the TTL | a new `CacheEntry` gets a new timestamp |
| expired `get` removes the key from the policy too | no ghost key for LRU to name as a victim later |
| expired `get` doesn't call `recordAccess` | no false "recently used" for an entry about to be deleted |
| no TTL: present after advancing ~100 years | `NO_TTL` really means never |
| `size()` counts an expired entry until it's read | documents Q1 |
| constructor rejects zero or negative TTL | validation |

**Why**
- **Overflow-safe comparison.** `now - writeTime >= ttl` stays correct when `nanoTime` wraps and when `ttl` is
  `Long.MAX_VALUE`. `now >= writeTime + ttl` does not: the addition overflows and turns negative.
- **Map and policy agree.** Same rule as in 02: every path that removes from the map also removes from the policy.

**Commit:** `Iteration 03 step 3: lazy expireAfterWrite on get`

---

## Step 4: expose TTL in the builder (done)

**Files**
- **Changed** `HotshelfBuilder.java`:
  - Fields `ttlNanos` (default "no TTL") and `ticker` (default `Ticker.system()`).
  - `public expireAfterWrite(Duration)`: null throws NPE; zero or negative throws IAE; too big for `long` nanos is
    clamped to `Long.MAX_VALUE` (Q4).
  - `public ticker(Ticker)`: null throws NPE (Q2).
  - `build()` passes TTL and ticker on both paths, bounded and unbounded (Q5).
- **Changed** `HotshelfBuilderTest.java`: validation (null, zero, negative, huge doesn't throw); end-to-end with a
  `FakeTicker` (put, advance 10 minutes, gone); an unbounded cache with TTL also expires.
- **Changed** `usage/FeatureTourTest.java`: section 9 "TTL in action" through the builder; class Javadoc no longer
  says TTL isn't wired in.

**Why**
- **Builder.** Two more optional settings. Validation lives in one place at the edge, so `LocalCache` never sees an
  invalid TTL.

**Commit:** `Iteration 03 step 4: expireAfterWrite in the builder`

---

## Step 5: docs and PR

- [03-ttl-expiry.md](03-ttl-expiry.md): tick the definition-of-done boxes; add a "Later" list.
- This file: tick the status table.
- `docs/decisions.md`: ADR-010 (`size()` counts expired-but-unread entries) and ADR-011 (huge TTL is clamped).
- `README.md`: tick the TTL box.
- `CLAUDE.md` "Current state": TTL has landed.
- Learning log: written by the author.
- PR description: patterns, SOLID principles, rejected alternatives.

---

## Things that are out of scope (and where they go)
- `expireAfterAccess` (sliding expiry): a stretch goal, and the trigger for the `Expiry` Strategy (Q3).
- Preferring an expired entry over the LRU victim when the cache is full: lazy expiry doesn't know which entries are
  expired without scanning, so a full cache may evict a live entry while dead ones sit around. Iteration 10.
- Background cleanup: iteration 10.
