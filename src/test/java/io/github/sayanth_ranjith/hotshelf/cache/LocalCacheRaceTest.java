package io.github.sayanth_ranjith.hotshelf.cache;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Shows why {@link LocalCache} needs {@link ConcurrentCache}. The race is replayed step by step with latches, so it
 * happens on every run instead of once in a while.
 */
class LocalCacheRaceTest {

	@Test
	void twoUnlockedPutsCanExceedMaximumSize() throws Exception {
		PausingPolicy<String> policy = new PausingPolicy<>();
		LocalCache<String, String> cache = new LocalCache<>(1, policy);
		cache.put("a", "1");

		// Thread 1 sees a full cache and picks "a" as the victim, then is paused before removing it.
		CompletableFuture<Void> thread1 = CompletableFuture.runAsync(() -> cache.put("b", "2"));
		policy.awaitPaused();

		// This thread runs a whole put in the gap: evicts "a", inserts "c".
		cache.put("c", "3");

		// Thread 1 continues with its outdated decision: "a" is already gone, so it frees nothing and inserts "b".
		policy.resume();
		thread1.get(10, TimeUnit.SECONDS);

		assertThat(cache.size()).as("maximumSize is 1").isEqualTo(2);
	}

}
