package io.github.sayanth_ranjith.hotshelf.stats;

import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe {@link StatsCounter}. No event is lost, but a {@link #snapshot()} taken while other threads are recording
 * may include one thread's hit and not another's simultaneous eviction, because the adders are read one by one.
 */
final class ConcurrentStatsCounter implements StatsCounter {

	private final LongAdder hits = new LongAdder();
	private final LongAdder misses = new LongAdder();
	private final LongAdder evictions = new LongAdder();

	@Override
	public void recordHit() {
		hits.increment();
	}

	@Override
	public void recordMiss() {
		misses.increment();
	}

	@Override
	public void recordEviction() {
		evictions.increment();
	}

	@Override
	public CacheStats snapshot() {
		return new CacheStats(hits.sum(), misses.sum(), evictions.sum());
	}

}
