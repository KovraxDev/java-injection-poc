package dev.cryo.switchboard.realmods;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.KeyMapping;

/**
 * Key mappings registered through Fabric's {@code KeyMappingHelper}, and who registered them. A
 * muted mod's keys stay in the Controls screen with their bindings, but read as never pressed.
 * Mods that read the keyboard directly (GLFW or {@code InputConstants}) aren't covered.
 */
public final class KeyLedger {
	private static final Map<KeyMapping, String> OWNERS = new IdentityHashMap<>();

	private KeyLedger() {}

	public static void registered(KeyMapping key) {
		String owner = Owners.ofClass(key.getClass());
		if (!Owners.mutable(owner)) owner = Owners.caller();
		if (!Owners.mutable(owner)) return;
		synchronized (OWNERS) {
			OWNERS.put(key, owner);
		}
	}

	/** True when this key belongs to a muted mod. Called on every key poll, so it's kept cheap. */
	public static boolean blocked(KeyMapping key) {
		if (!Mutes.any()) return false;
		String owner;
		synchronized (OWNERS) {
			owner = OWNERS.get(key);
		}
		return owner != null && Mutes.isMuted(owner);
	}

	/** For the self-test, which only has key names from {@link #describe}. */
	static boolean blockedByName(String name) {
		KeyMapping key;
		synchronized (OWNERS) {
			key = OWNERS.keySet().stream().filter(k -> k.getName().equals(name)).findFirst().orElse(null);
		}
		return key != null && blocked(key) && !key.isDown() && !key.consumeClick();
	}

	public static Map<String, Integer> counts() {
		Map<String, Integer> out = new LinkedHashMap<>();
		synchronized (OWNERS) {
			for (String owner : OWNERS.values()) out.merge(owner, 1, Integer::sum);
		}
		return out;
	}

	public static List<String> describe(String owner) {
		List<String> out = new ArrayList<>();
		synchronized (OWNERS) {
			OWNERS.forEach((k, o) -> {
				if (o.equals(owner)) out.add(k.getName());
			});
		}
		out.sort(null);
		return out;
	}
}
