package io.github.sayanth_ranjith.hotshelf.cache;

import io.github.sayanth_ranjith.hotshelf.eviction.EvictionPolicy;
import io.github.sayanth_ranjith.hotshelf.eviction.EvictionPolicyFactory;
import io.github.sayanth_ranjith.hotshelf.eviction.EvictionPolicyType;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Test-only LRU policy that freezes the first thread to ask for a victim, after the victim is chosen but before the
 * cache acts on it. This lets a test stop a {@code put} halfway and run something else in the gap.
 */
final class PausingPolicy<K> implements EvictionPolicy<K> {

	private final EvictionPolicy<K> lru = EvictionPolicyFactory.create(EvictionPolicyType.LRU);
	private final AtomicBoolean pauseNext = new AtomicBoolean(true);
	private final CountDownLatch paused = new CountDownLatch(1);
	private final CountDownLatch resume = new CountDownLatch(1);

	@Override
	public Optional<K> victim() {
		Optional<K> victim = lru.victim();
		if (pauseNext.getAndSet(false)) {
			paused.countDown();
			await(resume);
		}
		return victim;
	}

	/** Blocks until a thread is frozen inside {@link #victim()}. */
	void awaitPaused() {
		await(paused);
	}

	/** Lets the frozen thread continue. */
	void resume() {
		resume.countDown();
	}

	@Override
	public void recordInsert(K key) {
		lru.recordInsert(key);
	}

	@Override
	public void recordAccess(K key) {
		lru.recordAccess(key);
	}

	@Override
	public void recordRemoval(K key) {
		lru.recordRemoval(key);
	}

	@Override
	public void clear() {
		lru.clear();
	}

	private static void await(CountDownLatch latch) {
		try {
			if (!latch.await(10, TimeUnit.SECONDS)) {
				throw new IllegalStateException("timed out");
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
	}

}
