package io.github.sayanth_ranjith.hotshelf.stats;

/**
 * Receives events from a cache and counts them. The cache only writes to it; users read the resulting
 * {@link CacheStats}.
 */
public interface StatsCounter {

	/** A read found a live entry. */
	void recordHit();

	/** A read found nothing, or found an expired entry. */
	void recordMiss();

	/** The cache removed an entry by itself, because it was full or the entry had expired. */
	void recordEviction();

	/** The counts so far, as an immutable copy. */
	CacheStats snapshot();

	/** A new counter starting at zero, safe to share between threads. */
	static StatsCounter concurrent() {
		return new ConcurrentStatsCounter();
	}

	/** A counter that ignores every event and always reports zeros. */
	static StatsCounter disabled() {
		return DisabledStatsCounter.INSTANCE;
	}

}
