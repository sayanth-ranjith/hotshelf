# Iteration 06: Step-by-step prompts

Paste these one at a time. After each step, run the tests. Make sure you can explain the code in your own words before moving on.

---

## Step 1: Add the method to the interface only

> In hotshelf, add `V get(K key, Function<? super K, ? extends V> loader)` to the `Cache` interface with Javadoc. Don't implement it anywhere yet. Explain why the loader type is `Function<? super K, ? extends V>` and not just `Function<K, V>`.

✅ **You understand:** what `? super` / `? extends` buy you.

---

## Step 2: Simple version in `LocalCache` (no threads)

> Implement `get(key, loader)` in `LocalCache` the simple way: check, load on a miss, put, return. Throw NPE if the loader returns null (ADR-002). Write 3 tests: hit doesn't call the loader, miss calls it once and caches, null from the loader throws. Keep it short.

✅ **You understand:** read-through in its plainest form.

---

## Step 3: Show the stampede first, before fixing it

> In `ConcurrentCache`, implement `get(key, loader)` the naive way (check, load, put, with no in-flight map). Then write a test with 50 threads, a `CountDownLatch` start gate, and a loader that sleeps 50ms and increments an `AtomicInteger`. Assert the count is 1. I expect it to FAIL. Don't fix it yet. Explain why it fails.

✅ **You actually see the stampede.** The count will be something like 30–50. This step matters most for learning.

---

## Step 4: Add single-flight

> Now fix it with a `ConcurrentHashMap<K, CompletableFuture<V>> inFlight`. The winner is decided by `putIfAbsent`. The winner runs the loader outside the cache lock, puts the result, completes the future and removes the entry in `finally`. Losers call `join()`. Add comments on each line explaining what it does. Don't handle exceptions yet beyond the `finally`.

✅ **The Step 3 test now passes.** Read every comment.

---

## Step 5: Exceptions

> Handle loader exceptions: `completeExceptionally` so all waiters see the error, nothing gets cached, and the next call retries. Explain how `join()` wraps the exception (`CompletionException`) and unwrap it so callers get the original exception. Add tests: (a) all waiters see the exception, (b) nothing is cached, (c) the next call calls the loader again.

✅ **You understand:** why `finally` matters, and how `CompletionException` wrapping works.

---

## Step 6: Prove different keys don't block each other

> Write a test: key A's loader blocks on a latch, and key B loads while A is still stuck. Assert B returns quickly. Then explain what would happen to this test if I loaded while holding the cache lock.

✅ **You understand:** why "don't load under the lock" is the key design rule.

---

## Step 7: Document the deadlock trap

> Add Javadoc on `get(key, loader)` warning that a loader must not call `get` on the same cache for the same key (it deadlocks), like Caffeine's docs do. Show me a tiny example of code that would deadlock, but don't add it as a test.

---

## Step 8: Learning log

> Ask me 5 questions to check I understood this iteration (single-flight, why futures, why not per-key locks, `finally`, the lock rule). Don't give the answers until I reply. Then help me write the Learning log section from my answers.

---

## Tip

If any step's code feels too big, reply with:

- *"Explain this line by line"*, or
- *"Make it smaller, I'll write the rest myself"*

before moving on.