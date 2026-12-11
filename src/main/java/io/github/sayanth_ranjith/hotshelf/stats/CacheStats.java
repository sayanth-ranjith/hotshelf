package io.github.sayanth_ranjith.hotshelf.stats;

import java.util.Objects;

/**
 * An immutable snapshot of a cache's counts since it was created. It does not change when the cache is used again.
 * <p>
 * All counts are zero when the cache was built without
 * {@link io.github.sayanth_ranjith.hotshelf.HotshelfBuilder#recordStats() recordStats()}.
 *
 * @param hitCount      reads that found a live entry
 * @param missCount     reads that found nothing, or found an expired entry
 * @param evictionCount entries the cache removed by itself, because it was full or because a read found them expired.
 *                      Removals the caller asked for ({@code remove}, {@code clear}, overwriting) are not evictions.
 */
public record CacheStats(long hitCount, long missCount, long evictionCount) {

	static final CacheStats EMPTY = new CacheStats(0, 0, 0);

	/**
	 * @throws IllegalArgumentException if any count is negative
	 */
	public CacheStats {
		if (hitCount < 0 || missCount < 0 || evictionCount < 0) {
			throw new IllegalArgumentException("counts must not be negative: hitCount=" + hitCount + ", missCount="
					+ missCount + ", evictionCount=" + evictionCount);
		}
	}

	/** The number of reads: hits plus misses. */
	public long requestCount() {
		return hitCount + missCount;
	}

	/**
	 * The fraction of reads that were hits, from 0.0 to 1.0. With no reads yet it is 1.0, because nothing has missed;
	 * check {@link #requestCount()} to tell that apart from a perfect cache.
	 */
	public double hitRate() {
		long requests = requestCount();
		return requests == 0 ? 1.0 : (double) hitCount / requests;
	}

	/**
	 * The activity between two snapshots of the same cache: {@code later.minus(earlier)}.
	 *
	 * @throws NullPointerException     if {@code earlier} is null
	 * @throws IllegalArgumentException if a count in {@code earlier} is larger than in this snapshot
	 */
	public CacheStats minus(CacheStats earlier) {
		Objects.requireNonNull(earlier, "earlier");
		return new CacheStats(hitCount - earlier.hitCount, missCount - earlier.missCount,
				evictionCount - earlier.evictionCount);
	}

}
