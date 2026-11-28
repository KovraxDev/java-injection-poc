package dev.cryo.switchboard.realmods;

import java.util.Set;

/**
 * The set of muted mod ids, read on hot paths (every HUD frame, every key poll). It is replaced as a
 * whole, never edited in place, so readers don't need a lock.
 */
public final class Mutes {
	private static volatile Set<String> muted = Set.of();

	private Mutes() {}

	public static boolean isMuted(String modId) {
		Set<String> m = muted;
		return !m.isEmpty() && m.contains(modId);
	}

	public static boolean any() {
		return !muted.isEmpty();
	}

	public static Set<String> all() {
		return muted;
	}

	static void set(Set<String> ids) {
		muted = Set.copyOf(ids);
	}
}
