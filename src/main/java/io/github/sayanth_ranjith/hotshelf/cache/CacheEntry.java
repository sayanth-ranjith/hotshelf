package io.github.sayanth_ranjith.hotshelf.cache;

import java.util.Objects;

/**
 * A stored value and the {@link io.github.sayanth_ranjith.hotshelf.expiry.Ticker} reading taken when it was written.
 * Immutable: overwriting a key stores a new entry with a new write time.
 */
record CacheEntry<V>(V value, long writeTimeNanos) {

	CacheEntry {
		Objects.requireNonNull(value, "value");
	}

}
