# Iteration 06 steps: loading cache and stampede protection

This file breaks [06-loading-cache.md](06-loading-cache.md) into small steps. Each step is **one commit** on the
`iteration/06-loading-cache` branch. Each one compiles, keeps the build green and teaches one idea. We stop after every
step to review it. The author makes the commits.

The design, the patterns and the definition of done live in the main iteration doc. This file is the order of work,
the exact files each step touches, and the recommended answers to the open questions.

**Order:** first the API with the simplest correct implementation (load while holding the lock). Then a test that shows
the stampede in hand-written cache-aside code, so the problem is visible before it is solved. Then three moves on
`ConcurrentCache`, one problem each: stop blocking other keys, then single-flight, then failures. Each move is
driven by a test that the previous version fails.

| # | Step | New idea | Status |
|---|---|---|---|
| 0 | Housekeeping | Stats moved after v1 (ADR-012); branch from `main`; this plan written down | ☑ |
| 1 | `get(key, loader)` on `Cache` | Read-through API; the simplest correct version loads under the lock | ☐ |
| 2 | Reproduce the stampede | Each call is atomic, but "get, then load, then put" is not | ☐ |
| 3 | Load outside the lock | A slow key must not freeze other keys; the stampede comes back | ☐ |
| 4 | Single-flight | One in-flight `CompletableFuture` per key; followers wait for the leader's result | ☐ |
| 5 | Failures | Exceptions and `null` reach every waiter; nothing cached; `finally` cleanup | ☐ |
| 6 | Use it from the outside | Builder caches, the walkthrough and the feature tour switch to read-through | ☐ |
| 7 | Docs and PR | ADR-013, README box, CLAUDE.md state, learning log | ☐ |

---

## Open questions (recommendations, for the author to confirm)

### Q1. Is `get(key, loader)` abstract on `Cache`, or a `default` method?
- (a) Abstract. `LocalCache` and `ConcurrentCache` each implement it.
- (b) `default` method on `Cache` doing cache-aside: `get(key).orElseGet(() -> { load; put; return })`.
  `LocalCache` inherits it for free.

**Recommendation: (a).** The `default` is exactly the stampeding version. A decorator that forgets to override it
compiles and passes every single-threaded test, while silently losing stampede protection. An abstract method makes
every implementation decide. The cost is a few lines in `LocalCache`.

### Q2. Where do the in-flight futures live, and what guards them?
The plan says `ConcurrentHashMap<K, CompletableFuture<V>>` next to the cache lock. That leaves a gap:
1. Thread B checks the cache under the lock: miss. B releases the lock.
2. Leader A finishes: it puts the value and removes its in-flight entry.
3. B calls `inFlight.computeIfAbsent(key, ...)`: there is no entry, so B becomes a new leader and loads **again**.

Two structures (the cache and the in-flight map) are being checked and changed together, so they need **one** lock.
- (a) `ConcurrentHashMap`, as planned. Rare duplicate loads; the "exactly once" test can be flaky.
- (b) A plain `HashMap<K, CompletableFuture<V>>` guarded by the **same** `ReentrantLock` as the delegate. "Check the
  cache, else join or register a load" is one critical section, and "put the value and remove the in-flight entry" is
  another. The loader itself still runs outside the lock.

**Recommendation: (b).** It is simpler (no second concurrency mechanism) and exact. Record it as **ADR-013**, with (a)
as the rejected option and the three-line interleaving above as the reason.

### Q3. What exception does a follower see when the loader throws?
`future.join()` wraps the failure in a `CompletionException`.
- (a) Let followers see the `CompletionException`.
- (b) Unwrap it: followers rethrow the loader's original `RuntimeException` or `Error`, the same as the leader.

**Recommendation: (b).** The caller shouldn't be able to tell whether it was the leader or a follower. Caffeine also
propagates the loader's unchecked exception as is. (The stack trace is the leader's thread; say so in the Javadoc.)

### Q4. What if the loader returns `null`?
**Recommendation: `NullPointerException` for the leader and every follower, and nothing cached** (ADR-002). Caffeine
treats `null` as "absent", but hotshelf has no `null` values anywhere. Users who need "not found" cached use
`Optional<User>` as the value type, as ADR-002 already says.

### Q5. What if someone calls `put` or `remove` on the key while it is loading?
Example: `rename()` in the walkthrough saves the new row and calls `remove(id)`. A load that read the *old* row a
moment earlier then puts it, and the stale value stays cached until TTL or eviction.
- (a) Accept it for now and document it in the Javadoc.
- (b) Discard the load result if the key was written or removed during the load (a per-key version number).

**Recommendation: (a).** It is the classic "cache invalidation is hard" race, and it deserves its own iteration.
Add it to the "Later" list (v4's invalidation iteration is a good home).

### Q6. What if a loader calls `get(sameKey, loader)` on the same cache?
The leader would wait on its own future forever (a deadlock). Caffeine documents this as not allowed.
**Recommendation: document it in the Javadoc and add it to "Later".** Detecting it would mean remembering the leader
thread per key; that is cheap but not needed to learn single-flight.

### Q7. How do the tests prove followers really waited, without `Thread.sleep`?
The plan's "a loader that sleeps briefly" breaks the "no `Thread.sleep` in tests" rule.
**Recommendation:** the leader's loader blocks on a `CountDownLatch` gate. Followers are started after the leader is
inside the loader. The test waits until every follower is `WAITING` (reuse `awaitWaitingOrTerminated` from
`ConcurrentCacheTest`, moving it to a small shared test helper), then opens the gate. Update the definition-of-done
wording in `06-loading-cache.md` in step 7.

---

## Step 0: housekeeping (done)

- Statistics moved to after the v1 release (ADR-012). The "a load counts as a miss" item moved from this iteration's
  definition of done to iteration 05's.
- `iteration/06-loading-cache` created from `main`.
- This plan is written down.

---

## Step 1: `get(key, loader)` on `Cache`

**Files**
- **Changed** `Cache.java`: `V get(K key, Function<? super K, ? extends V> loader)`. Javadoc: returns the cached value,
  or calls `loader`, stores and returns its result; `null` key, `null` loader or `null` result throws
  `NullPointerException`; a loader exception propagates and nothing is stored.
- **Changed** `cache/LocalCache.java`: the obvious single-threaded version.
  ```java
  @Override
  public V get(K key, Function<? super K, ? extends V> loader) {
  	Objects.requireNonNull(loader, "loader");
  	Optional<V> cached = get(key);
  	if (cached.isPresent()) {
  		return cached.get();
  	}
  	V value = Objects.requireNonNull(loader.apply(key), "loader returned null");
  	put(key, value);
  	return value;
  }
  ```
- **Changed** `cache/ConcurrentCache.java`: delegate under the lock, like every other method. The loader runs while
  the lock is held.
- **Changed** `CacheContractTest.java` (so every implementation gets them):

| Test | Proves |
|---|---|
| hit: loader never called | read-through doesn't reload what it has |
| miss: loader called once with the key; value returned and stored | the basic flow |
| second call is a hit | the loaded value was really cached |
| loader returns `null`: NPE, nothing stored | Q4 / ADR-002 |
| loader throws: same exception, nothing stored | failures aren't cached |
| `null` key or `null` loader: NPE | null rules |
| bounded cache: a load can evict | a load is a normal `put` |

- **Changed** `ConcurrentCacheTest.java`: add `GET_LOADING` to the `Operation` enum, so "every operation waits for a
  put in progress" covers it.

**Why**
- **Read-through vs cache-aside.** Today every caller writes "get, else load, then put" by hand (see
  `CacheAsideWalkthroughTest.UserService.find`). Now the cache owns that flow. The caller supplies *how* to load; the
  cache decides *when*. The loader is a lightweight **Strategy** passed as a functional interface.
- **Simplest correct version first.** Loading under the lock can't stampede: only one thread is inside at a time, and
  the second thread finds the value. It is correct, and step 3 shows why it is still not good enough.

**Commit:** `Iteration 06 step 1: add get(key, loader)`

---

## Step 2: reproduce the stampede in hand-written cache-aside

**Files**
- **New** `cache/CacheAsideStampedeTest.java`: N threads run the hand-written version against a `ConcurrentCache`:
  `cache.get(key).orElseGet(() -> { load; cache.put(...); })`. The loader counts calls and then waits on a
  `CountDownLatch(N)`: each call counts down and waits for the rest. The latch can only open if **all N** threads
  are inside the loader at once, so the test proves N loads on every run, not once in a while.

**Why**
- **Atomic calls are not an atomic sequence.** `ConcurrentCache` makes each call safe, and its class Javadoc already
  warns that "a sequence of calls is not". This is that warning, made visible. It is the same lesson as
  `LocalCacheRaceTest` in iteration 04, one level up.
- This test stays green forever. It documents why `get(key, loader)` exists.

**Commit:** `Iteration 06 step 2: reproduce the stampede in hand-written cache-aside`

---

## Step 3: load outside the lock

**Files**
- **Changed** `ConcurrentCacheTest.java`: new test "a slow load doesn't block other keys". The loader for `"a"` blocks
  on a gate. While it is blocked, `get("b", loader)` and `put("c", ...)` on other threads complete. Then the gate opens.
  This test fails on step 1's version.
- **Changed** `cache/ConcurrentCache.java`: check the cache under the lock; on a miss, release the lock, run the loader,
  then `put` under the lock.
- **Changed** `CacheAsideStampedeTest` (or a new test next to it): the same N-thread latch test against
  `get(key, loader)` now also proves N loads. Name it so it reads as a known gap, e.g.
  `withoutSingleFlightEveryMissLoads`. Step 4 replaces it.

**Why**
- **Never hold a lock while calling code you don't control.** The loader may be a 2-second database query. Under the
  lock, every `get` of every key waits for it: one slow key freezes the whole cache.
- The fix brings the stampede straight back. That's the point of this step: the two problems pull in opposite
  directions, and step 4 needs a new idea to solve both.

**Commit:** `Iteration 06 step 3: run the loader outside the cache lock`

---

## Step 4: single-flight

**Files**
- **Changed** `cache/ConcurrentCache.java`:
  - Field `private final Map<K, CompletableFuture<V>> inFlight = new HashMap<>();` with a comment: guarded by `lock` (Q2).
  - `get(key, loader)`:
    1. Under the lock: a cache hit returns. Otherwise, if `inFlight` has a future for the key, remember it as a
       follower. Otherwise create a future, put it in `inFlight` and become the leader.
    2. A follower calls `future.join()` outside the lock.
    3. The leader runs the loader outside the lock. Then, under the lock, it `put`s the value and removes the
       `inFlight` entry. Outside the lock it completes the future.
  - Class Javadoc: which lock guards which state, and the Q5 and Q6 caveats.
- **Changed** tests: `withoutSingleFlightEveryMissLoads` from step 3 becomes `concurrentMissesLoadOnce`:
  the leader's loader blocks on a gate; N-1 followers start and the test waits until all are `WAITING` (Q7); the gate
  opens; the loader ran **once** and every thread got the **same instance**.
- Two different keys still load in parallel: the step 3 test keeps passing unchanged.

**Why**
- **Single-flight** (concurrency pattern): concurrent misses for one key share one load. Different keys don't share
  anything, so they still load in parallel.
- **`CompletableFuture` as a promise.** The leader registers "a value is coming" *before* it has the value. A future
  also carries an exception, which step 5 needs.
- **Rejected: a lock per key.** It works, but the locks must be cleaned up or the map grows forever, and a lock can't
  hand the result or the exception to the waiters. A future does both and disappears when the load ends.
- **One lock for both structures** (Q2, ADR-013): check-then-act across the cache and `inFlight` must be atomic.

**Commit:** `Iteration 06 step 4: single-flight loading with in-flight futures`

---

## Step 5: failures

**Files**
- **Changed** `cache/ConcurrentCache.java`: the leader wraps the load in `try` / `catch` / `finally`:
  - on an exception or a `null` result: complete the future exceptionally, rethrow to the leader;
  - in `finally`, under the lock: remove the `inFlight` entry, whatever happened;
  - followers unwrap `CompletionException` and rethrow the cause (Q3).
- **Changed** `ConcurrentCacheTest.java`:

| Test | Proves |
|---|---|
| loader throws: leader and every follower see the same exception | Q3 |
| after a failure, nothing is cached and the next call loads again | no "loading forever" key; failures aren't cached |
| loader returns `null`: NPE for everyone, nothing cached | Q4 |
| a failed load of `"a"` doesn't affect a load of `"b"` | failures are per key |

**Why**
- **The `finally` pitfall** from the plan: without it, a thrown loader leaves the key "loading" forever, and every
  later caller waits on a future that will never complete.

**Commit:** `Iteration 06 step 5: propagate load failures to every waiter`

---

## Step 6: use it from the outside

**Files**
- **Changed** `HotshelfTest.java`: a builder cache loads once under concurrent misses (the builder already returns a
  `ConcurrentCache`, so no builder change is needed).
- **Changed** `usage/CacheAsideWalkthroughTest.java`: `UserService.find` becomes
  `cache.get(id, repository::findById)`. The hand-written version stays in the Javadoc or a comment as "before".
- **Changed** `usage/FeatureTourTest.java`: new section "Load on miss: read-through and single-flight".

**Why**
- The README's v1 sample uses `users.get("42", id -> userRepository.findById(id))`. This step makes it real.

**Commit:** `Iteration 06 step 6: use read-through loading in the usage tests`

---

## Step 7: docs and PR

- [06-loading-cache.md](06-loading-cache.md): tick the definition-of-done boxes; replace "a loader that sleeps
  briefly" with the gate-latch wording (Q7); replace the `ConcurrentHashMap` in the scope with Q2's answer; add a
  "Later" list.
- This file: tick the status table.
- `docs/decisions.md`: ADR-013 (in-flight futures guarded by the cache lock, Q2).
- `README.md`: tick the "Loading cache" box.
- `CLAUDE.md` "Current state": `get(key, loader)` with single-flight has landed.
- `docs/design-principles.md`: add single-flight to the patterns table.
- Learning log: written by the author.
- PR description: patterns, SOLID principles, rejected alternatives.

---

## Things that are out of scope (and where they go)
- Async API (`CompletableFuture<V> getAsync(key, loader)`): a stretch goal.
- Refresh-ahead (reload before an entry expires, so readers never wait): later.
- A `put` or `remove` during a load being overwritten by the load's stale result (Q5): v4, cross-instance invalidation.
- Detecting a recursive load of the same key (Q6): later, if it ever bites.
- Load statistics (successes, failures, load time): with iteration 05, after v1.
