package io.github.sayanth_ranjith.hotshelf.stats;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class StatsCounterTest {

	@Test
	void concurrentCounterCountsEachEventSeparately() {
		StatsCounter counter = StatsCounter.concurrent();
		counter.recordHit();
		counter.recordHit();
		counter.recordHit();
		counter.recordMiss();
		counter.recordMiss();
		counter.recordEviction();

		assertThat(counter.snapshot()).isEqualTo(new CacheStats(3, 2, 1));
	}

	@Test
	void snapshotDoesNotChangeAfterwards() {
		StatsCounter counter = StatsCounter.concurrent();
		CacheStats before = counter.snapshot();

		counter.recordHit();

		assertThat(before.hitCount()).isZero();
		assertThat(counter.snapshot().hitCount()).isEqualTo(1);
	}

	@Test
	void disabledCounterIgnoresEverythingAndAllocatesNothing() {
		StatsCounter counter = StatsCounter.disabled();
		CacheStats before = counter.snapshot();

		counter.recordHit();
		counter.recordMiss();
		counter.recordEviction();

		assertThat(counter.snapshot()).isEqualTo(new CacheStats(0, 0, 0)).isSameAs(before);
		assertThat(StatsCounter.disabled()).isSameAs(counter);
	}

}
