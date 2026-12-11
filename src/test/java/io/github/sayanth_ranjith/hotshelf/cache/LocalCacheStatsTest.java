package io.github.sayanth_ranjith.hotshelf.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import io.github.sayanth_ranjith.hotshelf.expiry.FakeTicker;
import io.github.sayanth_ranjith.hotshelf.stats.CacheStats;
import io.github.sayanth_ranjith.hotshelf.stats.StatsCounter;
import org.junit.jupiter.api.Test;

import java.time.Duration;

/**
 * Which {@link LocalCache} events count as a hit, a miss or an eviction.
 */
class LocalCacheStatsTest {

	private static final Duration TTL = Duration.ofMinutes(10);

	private final FakeTicker ticker = new FakeTicker();
	private final LocalCache<String, String> cache = new LocalCache<>(2, new InsertionOrderPolicy<>(), TTL.toNanos(),
			ticker, StatsCounter.concurrent());

	// --- reads ---

	@Test
	void readingAPresentKeyIsAHit() {
		cache.put("a", "1");

		cache.get("a");

		assertStats(1, 0, 0);
	}

	@Test
	void readingAMissingKeyIsAMiss() {
		cache.get("missing");

		assertStats(0, 1, 0);
	}

	// --- evictions ---

	@Test
	void makingRoomForANewKeyIsAnEviction() {
		cache.put("a", "1");
		cache.put("b", "2");

		cache.put("c", "3");

		assertStats(0, 0, 1);
	}

	@Test
	void readingAnExpiredEntryIsAMissAndAnEviction() {
		cache.put("a", "1");
		ticker.advance(TTL);

		cache.get("a");

		assertStats(0, 1, 1);
	}

	@Test
	void anExpiredEntryIsEvictedOnlyOnce() {
		cache.put("a", "1");
		ticker.advance(TTL);

		cache.get("a");
		cache.get("a");

		assertStats(0, 2, 1);
	}

	@Test
	void anExpiredEntryNobodyReadIsNotCountedYet() {
		cache.put("a", "1");

		ticker.advance(TTL);

		assertStats(0, 0, 0);
	}

	// --- what does not count ---

	@Test
	void writesAndExplicitRemovalsAreNotCounted() {
		cache.put("a", "1");
		cache.put("a", "2");
		cache.remove("a");
		cache.remove("missing");
		cache.put("b", "1");
		cache.clear();
		cache.size();

		assertStats(0, 0, 0);
	}

	@Test
	void overwritingAnExpiredEntryIsNotAnEviction() {
		cache.put("a", "1");
		ticker.advance(TTL);

		cache.put("a", "2");

		assertStats(0, 0, 0);
	}

	@Test
	void clearKeepsTheCounts() {
		cache.put("a", "1");
		cache.get("a");

		cache.clear();

		assertStats(1, 0, 0);
	}

	@Test
	void rejectsNullCounter() {
		assertThatNullPointerException()
				.isThrownBy(() -> new LocalCache<String, String>(2, new InsertionOrderPolicy<>(), 1, ticker, null))
				.withMessage("stats");
	}

	private void assertStats(long hits, long misses, long evictions) {
		assertThat(cache.stats()).isEqualTo(new CacheStats(hits, misses, evictions));
	}

}
