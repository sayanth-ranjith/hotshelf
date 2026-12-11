package io.github.sayanth_ranjith.hotshelf.stats;

/**
 * Null Object counter for caches built without stats. It has no state, so one instance serves every cache.
 */
enum DisabledStatsCounter implements StatsCounter {

	INSTANCE;

	@Override
	public void recordHit() {
	}

	@Override
	public void recordMiss() {
	}

	@Override
	public void recordEviction() {
	}

	@Override
	public CacheStats snapshot() {
		return CacheStats.EMPTY;
	}

}
