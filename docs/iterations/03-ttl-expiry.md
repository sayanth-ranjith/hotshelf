# Iteration 03: TTL expiry

## Goal
Entries can expire a fixed time after they were written (`expireAfterWrite`). Expired entries are never returned.

```java
Hotshelf.<String, User>builder()
        .maximumSize(1_000)
        .expireAfterWrite(Duration.ofMinutes(10))
        .build();
```

## Concepts you'll learn
- **Staleness.** The source of truth changes and the cache doesn't know. TTL bounds *how* stale data can get.
- **Lazy expiry**: check the timestamp on read and treat an expired entry as a miss. It's cheap and needs no background threads,
  but expired entries keep using memory until they are touched or evicted. Redis uses lazy expiry plus periodic sampling.
  We add active sweeping in iteration 10.
- **Testable time**, and why `System.nanoTime()` beats `currentTimeMillis()` for measuring durations (ADR-004).

## Scope
**In**
- `Ticker` interface + `Ticker.system()`; a `FakeTicker` in test sources with `advance(Duration)`.
- Store values wrapped in a small `CacheEntry<V>(V value, long writeTimeNanos)` record.
- On `get`, if `now - writeTime >= ttl`, remove the entry (from store **and** policy) and return empty.
- Builder: `expireAfterWrite(Duration)` and a public `ticker(Ticker)`, so users can test their own code without
  sleeping (decided in the steps doc, Q2).

**Out**
- `expireAfterAccess` (sliding expiry). It's a good stretch exercise once this works. It is also the **trigger** to
  move `isExpired` out of `LocalCache` into an `Expiry` Strategy (with a `NeverExpire` Null Object), because a
  second rule gives `LocalCache` a second reason to change (SRP).
- Background cleanup (iteration 10).

## Design

| Decision | Pattern / principle | Why |
|---|---|---|
| `Ticker` injected into `LocalCache` | **DIP** | High-level policy ("is this expired?") doesn't depend on a low-level detail (the system clock). It also makes tests instant. |
| `CacheEntry` record holds value and metadata | **Immutable value object** | A new entry on every write; nothing to mutate by mistake |
| Expiry check in one private method `isExpired(entry, now)` | **SRP** within the class | One place to change when `expireAfterAccess` arrives |
| `expireAfterWrite(Duration)` and `ticker(Ticker)` on the builder | **Builder** | User-facing validation and `Duration` → nanos conversion happen once, at the edge. `LocalCache` only ever sees a valid `long`. |

**Decided:** `size()` counts expired-but-not-yet-removed entries, so it's O(1) and an upper bound (ADR-010). A TTL too
large for `long` nanos is clamped to "never expires" (ADR-011).

**Rejected:**
- *An `Expiry` Strategy now* (`ExpireAfterWrite` plus a `NeverExpire` Null Object). With only one rule it would be an
  interface with one real implementation (YAGNI). Extracted when a second rule arrives; see "Later".
- *A second `Map<K, Long>` of write times* instead of `CacheEntry`. Two maps that every put, remove and evict must keep
  in sync is the same drift risk as map vs. policy in iteration 02.
- *`writeTime + ttl <= now`*. The addition overflows for huge TTLs and when `nanoTime` wraps.

## Definition of done
- [x] Entry is returned just before TTL and absent at TTL. Tests use `FakeTicker`, with no sleeps.
- [x] Overwriting a key resets its TTL.
- [x] An expired entry is removed from the eviction policy too.
- [x] No TTL configured → entries never expire, and there's no overhead beyond storing the timestamp.
- [x] Builder rejects zero or negative durations.

## Later
- `expireAfterAccess`: the second expiry rule, and the trigger to extract the `Expiry` Strategy (see "Out" above).
- When the cache is full, prefer evicting an expired entry over the LRU victim. Lazy expiry can't find expired entries
  without a scan, so today a live entry may be evicted while dead ones sit in the map (iteration 10).
- Exact `size()` and memory reclaimed for keys that are never read again: the background sweeper (iteration 10).

## Pitfalls
- Comparing nanoTime values with `a < b` instead of `a - b < 0`. `nanoTime` can overflow, and only differences are meaningful.
- Calling `recordAccess` for an entry that turns out to be expired.

## Learning log
*(fill in after the iteration)*
