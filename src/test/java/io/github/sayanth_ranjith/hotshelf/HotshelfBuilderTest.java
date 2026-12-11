package io.github.sayanth_ranjith.hotshelf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import io.github.sayanth_ranjith.hotshelf.eviction.EvictionPolicyType;
import io.github.sayanth_ranjith.hotshelf.expiry.FakeTicker;
import io.github.sayanth_ranjith.hotshelf.stats.CacheStats;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

/**
 * Builder options and validation, tested only through the public API.
 */
class HotshelfBuilderTest {

	private final HotshelfBuilder<String, String> builder = Hotshelf.builder();

	// --- validation ---

	@ParameterizedTest
	@ValueSource(longs = {0, -1, Long.MIN_VALUE})
	void maximumSizeRejectsNonPositiveValues(long size) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> builder.maximumSize(size))
				.withMessageContaining("maximumSize must be positive");
	}

	@Test
	void evictionPolicyRejectsNull() {
		assertThatNullPointerException().isThrownBy(() -> builder.evictionPolicy(null)).withMessage("evictionPolicy");
	}

	@Test
	void evictionPolicyWithoutMaximumSizeIsRejectedAtBuild() {
		builder.evictionPolicy(EvictionPolicyType.LRU);

		assertThatIllegalStateException().isThrownBy(builder::build).withMessageContaining("requires maximumSize");
	}

	// --- unbounded ---

	@Test
	void withoutMaximumSizeTheCacheIsUnbounded() {
		Cache<String, String> cache = builder.build();

		for (int i = 0; i < 10_000; i++) {
			cache.put("k" + i, "v");
		}

		assertThat(cache.size()).isEqualTo(10_000);
		assertThat(cache.get("k0")).contains("v");
	}

	// --- bounded, LRU end to end ---

	@Test
	void lruEvictsTheLeastRecentlyUsedEntry() {
		Cache<String, String> cache = builder.maximumSize(3).evictionPolicy(EvictionPolicyType.LRU).build();
		cache.put("A", "1");
		cache.put("B", "2");
		cache.put("C", "3");

		cache.get("A");
		cache.put("D", "4");

		assertThat(cache.get("B")).isEmpty();
		assertThat(cache.get("A")).contains("1");
		assertThat(cache.get("C")).contains("3");
		assertThat(cache.get("D")).contains("4");
		assertThat(cache.size()).isEqualTo(3);
	}

	@Test
	void maximumSizeAloneDefaultsToLru() {
		Cache<String, String> cache = builder.maximumSize(3).build();
		cache.put("A", "1");
		cache.put("B", "2");
		cache.put("C", "3");

		cache.get("A");
		cache.put("D", "4");

		assertThat(cache.get("B")).isEmpty();
		assertThat(cache.get("A")).contains("1");
	}

	@Test
	void sizeNeverExceedsMaximumSize() {
		Cache<String, String> cache = builder.maximumSize(5).build();

		for (int i = 0; i < 100; i++) {
			cache.put("k" + i, "v");
			assertThat(cache.size()).isLessThanOrEqualTo(5);
		}
	}

	// --- TTL validation ---

	@Test
	void expireAfterWriteRejectsNull() {
		assertThatNullPointerException().isThrownBy(() -> builder.expireAfterWrite(null)).withMessage("duration");
	}

	@ParameterizedTest
	@ValueSource(longs = {0, -1})
	void expireAfterWriteRejectsZeroAndNegative(long nanos) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> builder.expireAfterWrite(Duration.ofNanos(nanos)))
				.withMessageContaining("expireAfterWrite must be positive");
	}

	@Test
	void hugeExpireAfterWriteIsClampedToNeverExpires() {
		FakeTicker ticker = new FakeTicker();
		Cache<String, String> cache = builder.expireAfterWrite(Duration.ofDays(365L * 1000)).ticker(ticker).build();
		cache.put("a", "1");

		ticker.advance(Duration.ofDays(365L * 200));

		assertThat(cache.get("a")).contains("1");
	}

	@Test
	void tickerRejectsNull() {
		assertThatNullPointerException().isThrownBy(() -> builder.ticker(null)).withMessage("ticker");
	}

	// --- TTL end to end ---

	@Test
	void boundedCacheWithTtlExpiresEntries() {
		FakeTicker ticker = new FakeTicker();
		Cache<String, String> cache = builder.maximumSize(10)
				.expireAfterWrite(Duration.ofMinutes(10))
				.ticker(ticker)
				.build();
		cache.put("a", "1");

		ticker.advance(Duration.ofMinutes(10));

		assertThat(cache.get("a")).isEmpty();
	}

	@Test
	void unboundedCacheWithTtlExpiresEntries() {
		FakeTicker ticker = new FakeTicker();
		Cache<String, String> cache = builder.expireAfterWrite(Duration.ofMinutes(10)).ticker(ticker).build();
		cache.put("a", "1");

		ticker.advance(Duration.ofMinutes(9));
		assertThat(cache.get("a")).contains("1");

		ticker.advance(Duration.ofMinutes(1));
		assertThat(cache.get("a")).isEmpty();
	}

	@Test
	void withoutExpireAfterWriteEntriesNeverExpire() {
		FakeTicker ticker = new FakeTicker();
		Cache<String, String> cache = builder.maximumSize(10).ticker(ticker).build();
		cache.put("a", "1");

		ticker.advance(Duration.ofDays(365L * 100));

		assertThat(cache.get("a")).contains("1");
	}

	// --- stats ---

	@Test
	void recordStatsCountsOnABoundedCache() {
		Cache<String, String> cache = builder.maximumSize(1).recordStats().build();
		cache.put("a", "1");
		cache.put("b", "2");

		cache.get("a");
		cache.get("b");

		assertThat(cache.stats()).isEqualTo(new CacheStats(1, 1, 1));
	}

	@Test
	void recordStatsCountsOnAnUnboundedCache() {
		Cache<String, String> cache = builder.recordStats().build();
		cache.put("a", "1");

		cache.get("a");
		cache.get("missing");

		assertThat(cache.stats()).isEqualTo(new CacheStats(1, 1, 0));
	}

	@Test
	void withoutRecordStatsEveryCountIsZero() {
		Cache<String, String> cache = builder.maximumSize(1).build();
		cache.put("a", "1");
		cache.put("b", "2");

		cache.get("a");
		cache.get("b");

		assertThat(cache.stats()).isEqualTo(new CacheStats(0, 0, 0));
	}

	@Test
	void cachesFromTheSameBuilderCountSeparately() {
		builder.recordStats();
		Cache<String, String> first = builder.build();
		Cache<String, String> second = builder.build();

		first.get("missing");

		assertThat(first.stats().missCount()).isEqualTo(1);
		assertThat(second.stats().missCount()).isZero();
	}

}
