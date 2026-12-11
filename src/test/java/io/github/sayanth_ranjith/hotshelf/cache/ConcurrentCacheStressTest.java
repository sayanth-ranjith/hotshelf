package io.github.sayanth_ranjith.hotshelf.cache;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.sayanth_ranjith.hotshelf.Cache;
import io.github.sayanth_ranjith.hotshelf.Hotshelf;
import io.github.sayanth_ranjith.hotshelf.eviction.EvictionPolicy;
import io.github.sayanth_ranjith.hotshelf.eviction.EvictionPolicyFactory;
import io.github.sayanth_ranjith.hotshelf.eviction.EvictionPolicyType;
import io.github.sayanth_ranjith.hotshelf.stats.CacheStats;
import io.github.sayanth_ranjith.hotshelf.stats.StatsCounter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.IntConsumer;

/**
 * Many threads on one cache. The tests check invariants, not exact contents, because the interleaving is random.
 */
class ConcurrentCacheStressTest {

	private static final int THREADS = 8;
	private static final int OPERATIONS = 50_000;
	private static final int MAXIMUM_SIZE = 100;

	@Test
	void mapAndPolicyStayInSync() throws Exception {
		EvictionPolicy<Integer> policy = EvictionPolicyFactory.create(EvictionPolicyType.LRU);
		// Time moves one tick per read, so entries also expire during the run.
		AtomicLong clock = new AtomicLong();
		Cache<Integer, Integer> cache = new ConcurrentCache<>(
				new LocalCache<>(MAXIMUM_SIZE, policy, 1_000, clock::incrementAndGet));

		runTogether(thread -> {
			SplittableRandom random = new SplittableRandom(thread);
			for (int i = 0; i < OPERATIONS; i++) {
				int key = random.nextInt(MAXIMUM_SIZE * 2);
				int dice = random.nextInt(1_000);
				if (dice == 0) {
					cache.clear();
				} else if (dice < 100) {
					cache.remove(key);
				} else if (dice < 500) {
					cache.put(key, key);
				} else {
					cache.get(key).ifPresent(value -> assertThat(value).isEqualTo(key));
				}
				if (cache.size() > MAXIMUM_SIZE) {
					throw new AssertionError("size exceeded maximumSize");
				}
			}
		});

		// Same number of keys on both sides, and removing the policy's keys empties the map: the key sets are equal.
		List<Integer> trackedKeys = drain(policy);
		assertThat(trackedKeys).hasSize(cache.size());
		trackedKeys.forEach(cache::remove);
		assertThat(cache.size()).isZero();
	}

	@Test
	void noWriteIsLostInACacheFromTheBuilder() throws Exception {
		Cache<Integer, Integer> cache = Hotshelf.<Integer, Integer>builder().build();

		runTogether(thread -> {
			for (int i = 0; i < OPERATIONS; i++) {
				cache.put(thread * OPERATIONS + i, i);
			}
		});

		assertThat(cache.size()).isEqualTo(THREADS * OPERATIONS);
	}

	@Test
	void statsAreExact() throws Exception {
		// The TTL is short enough that entries leave both by expiring and by being evicted for size.
		AtomicLong clock = new AtomicLong();
		Cache<Integer, Integer> cache = new ConcurrentCache<>(
				new LocalCache<>(MAXIMUM_SIZE, EvictionPolicyFactory.create(EvictionPolicyType.LRU), MAXIMUM_SIZE,
						clock::incrementAndGet, StatsCounter.concurrent()));
		LongAdder hits = new LongAdder();
		LongAdder misses = new LongAdder();

		runTogether(thread -> {
			SplittableRandom random = new SplittableRandom(thread);
			for (int i = 0; i < OPERATIONS; i++) {
				int key = thread * OPERATIONS + i;
				cache.put(key, i);
				// Read back one of this thread's recent keys, which may be live, expired or already evicted.
				int recentKey = key - random.nextInt(Math.min(i + 1, 50));
				(cache.get(recentKey).isPresent() ? hits : misses).increment();
			}
		});

		CacheStats stats = cache.stats();
		assertThat(stats.hitCount()).isEqualTo(hits.sum());
		assertThat(stats.missCount()).isEqualTo(misses.sum());
		// Every key is put once and never removed by the caller, so a key that is gone was evicted.
		assertThat(stats.evictionCount()).isEqualTo((long) THREADS * OPERATIONS - cache.size());
	}

	/** Runs {@code task} on {@link #THREADS} threads that all start at the same moment. Rethrows any failure. */
	private static void runTogether(IntConsumer task) throws Exception {
		CountDownLatch ready = new CountDownLatch(THREADS);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(THREADS, Thread.ofPlatform().daemon().factory());
		try {
			List<Future<?>> results = new ArrayList<>();
			for (int i = 0; i < THREADS; i++) {
				int thread = i;
				results.add(pool.submit(() -> {
					ready.countDown();
					start.await();
					task.accept(thread);
					return null;
				}));
			}
			ready.await();
			start.countDown();
			for (Future<?> result : results) {
				result.get(60, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
		}
	}

	/** Empties the policy and returns every key it was tracking. */
	private static <K> List<K> drain(EvictionPolicy<K> policy) {
		List<K> keys = new ArrayList<>();
		Optional<K> victim = policy.victim();
		while (victim.isPresent()) {
			keys.add(victim.get());
			policy.recordRemoval(victim.get());
			victim = policy.victim();
		}
		return keys;
	}

}
