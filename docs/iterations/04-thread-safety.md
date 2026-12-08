# Iteration 04: Thread safety

## Goal
Caches built by `Hotshelf.builder()` are safe to use from many threads at once.

## Concepts you'll learn
- **Race conditions.** Two threads doing `put` at once can corrupt the linked list, for example by leaving a node
  pointing at an unlinked neighbour, or exceed `maximumSize`.
- **Atomicity.** "Check size, then evict, then insert" must happen as one indivisible step.
- **Why an LRU read is a write.** `get` reorders the list, so a `ReadWriteLock` buys nothing here (ADR-003). This is the
  single most important insight of the iteration.
- **Visibility and happens-before.** A lock doesn't only exclude other threads. It also guarantees each thread sees the previous holder's writes.
- How to *test* concurrency: many threads, a `CountDownLatch` start gate, then check the invariants.

## Scope
**In**
- `ConcurrentCache<K, V> implements Cache<K, V>`: wraps any `Cache` and guards every call with one `ReentrantLock`.
- `LocalCache` stays completely unsynchronised. Its Javadoc says "not thread-safe".
- Builder always returns `new ConcurrentCache<>(new LocalCache<>(...))`.
- Multi-threaded stress tests.

**Out**
- Finer-grained (segmented) locking (iteration 11).

## Design

```
Cache ◄── ConcurrentCache (lock) ──wraps──► LocalCache (store + policy + ticker)
```

```java
public final class ConcurrentCache<K, V> implements Cache<K, V> {
    private final Cache<K, V> delegate;          // guarded by lock
    private final ReentrantLock lock = new ReentrantLock();

    public Optional<V> get(K key) {
        lock.lock();
        try { return delegate.get(key); }
        finally { lock.unlock(); }
    }
    ...
}
```

| Decision | Pattern / principle | Why |
|---|---|---|
| Locking in a wrapper with the same interface | **Decorator** | Adds a responsibility (thread safety) without modifying `LocalCache`, the same idea as `Collections.synchronizedMap`. |
| `LocalCache` stays single-threaded | **SRP** | Data structure logic is tested without thread noise, and concurrency logic is reviewed in one small class. |
| `ReentrantLock` over `synchronized` | Explicit API | Same semantics here, but it supports `tryLock` and timeouts. On Java 21 a virtual thread that blocks on `synchronized` also pins its carrier thread; `ReentrantLock` doesn't (fixed for `synchronized` in JDK 24). |
| Exclusive lock, not `ReentrantReadWriteLock` | Correctness first | LRU `get` mutates. See ADR-003. |

**Rejected:** `ConcurrentHashMap` as the store. It makes the *map* thread-safe, but the map plus the linked list together still
need to change atomically, so we'd need a lock anyway.

## The race, step by step
`maximumSize` is 1 and the cache holds `a`. `LocalCacheRaceTest` replays exactly this, using latches instead of luck:

| Thread 1: `put(b)` | Thread 2: `put(c)` | Map |
|---|---|---|
| Full, so the victim is `a`. *Paused.* | | `a` |
| | Full, evicts `a`, inserts `c` | `c` |
| Removes `a` (already gone), inserts `b` | | `c`, `b`: size 2, over the limit |

Thread 1 acted on a decision that was no longer true. This bug is called **check-then-act**. The lock fixes it by making
the check and the act one step that no other thread can get between.

## What the lock does not do
Each call is atomic, but a *sequence* of calls is not. Two threads can both miss on `get(k)`, both load from the
database and both `put(k)`. Nothing is corrupted, but the work is done twice. Iteration 06 solves that with `get(key, loader)`.

## Definition of done
- [x] `ConcurrentCache` passes the `CacheContractTest` suite.
- [x] Stress test: N threads × M random `put`, `get`, `remove` and `clear` calls; `size() <= maximumSize` throughout, and
      afterwards the LRU policy tracks exactly the keys in the store. The test owns the policy and drains it to check, so
      `LocalCache` needs no test-only method.
- [x] Every operation, including `size()` and `clear()`, waits while another thread is in the middle of a `put`.
- [x] Every lock acquisition is paired with `unlock()` in a `finally` block.

## Pitfalls
- Locking `get` but forgetting `size()` or `clear()`.
- Stress tests that "pass" because threads never actually overlapped. Use a start latch so they all begin together.

## Learning log
- **Without the lock, the tests fail loudly.** With the `lock()` calls removed, the stress tests died with a
  `ConcurrentModificationException` and a `ClassCastException` from inside `HashMap`. The map itself gets corrupted, not
  only our size limit.
- **An uncontended lock is cheap; a contended one is not.** Rough timing of `get` hits on an 8-CPU laptop (not JMH; real
  numbers come in iteration 07):

  | Cache | Threads | Total `get`s per second |
  |---|---|---|
  | `LocalCache` | 1 | ~12 million |
  | `ConcurrentCache` | 1 | ~12 million |
  | `ConcurrentCache` | 2 | ~5 million |
  | `ConcurrentCache` | 8 | ~6 million |

  More threads give *less* total throughput, because they queue for one lock and pay for handing it over. That is the
  problem segmented locking addresses in iteration 11.

*(author: add your own notes)*
