package dev.cryo.switchboard.realmods;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dev-only check, run with {@code ./gradlew runSelftest}: once the game has started, mute every
 * mutable mod in turn, check that its listeners are gone from the events and its keys read as
 * unpressed, unmute it, and check that everything is back in the same order. Writes the result to
 * {@code run/switchboard-selftest.txt}. The player's saved mutes aren't touched.
 */
public final class SelfTest {
	public static final String PROPERTY = "switchboard.selftest";

	private SelfTest() {}

	public static boolean requested() {
		return Boolean.getBoolean(PROPERTY);
	}

	/** @return true if every check passed */
	public static boolean run(RealMods mods, Path out) {
		List<String> lines = new ArrayList<>();
		boolean allOk = true;
		mods.setPersist(false);
		lines.add("Switchboard self-test");
		lines.add("mutable mods: " + RealMods.mutableMods());
		for (String id : RealMods.mutableMods()) {
			if (Mutes.isMuted(id)) {
				lines.add("SKIP " + id + ": already muted before the test");
				continue;
			}
			List<String> problems = new ArrayList<>();
			RealMods.Status before = mods.status(id);
			int activeBefore = EventLedger.active(id);
			Map<LedgerEvent, List<Object>> handlersBefore = snapshot(id);
			Map<LedgerEvent, Object> invokersBefore = invokers(handlersBefore.keySet());

			mods.mute(id);
			int activeMuted = EventLedger.active(id);
			if (activeMuted != 0) problems.add(activeMuted + " listeners still called after mute");
			for (LedgerEvent e : handlersBefore.keySet()) {
				if (invoker(e) == invokersBefore.get(e)) problems.add("invoker not rebuilt for " + EventLedger.eventName(e));
			}
			for (String key : KeyLedger.describe(id)) {
				if (!KeyLedger.blockedByName(key)) problems.add("key " + key + " still readable while muted");
			}

			mods.unmute(id);
			int activeAfter = EventLedger.active(id);
			if (activeAfter != activeBefore) problems.add("listeners back: " + activeAfter + ", expected " + activeBefore);
			Map<LedgerEvent, List<Object>> handlersAfter = snapshot(id);
			for (var en : handlersBefore.entrySet()) {
				if (!sameOrder(en.getValue(), handlersAfter.get(en.getKey()))) {
					problems.add("listener order changed in " + EventLedger.eventName(en.getKey()));
				}
			}
			if (Mutes.isMuted(id)) problems.add("still muted after unmute");

			String summary = id + ": " + before.events() + " events (" + activeBefore + " live), " + before.hud() + " HUD, "
					+ before.keys() + " keys, " + before.mixins().mixins() + " mixins";
			if (problems.isEmpty()) {
				lines.add("PASS " + summary);
			} else {
				allOk = false;
				lines.add("FAIL " + summary);
				for (String p : problems) lines.add("     " + p);
			}
		}
		lines.add(allOk ? "RESULT: PASS" : "RESULT: FAIL");
		try {
			Files.write(out, lines, StandardCharsets.UTF_8);
		} catch (IOException e) {
			lines.forEach(System.out::println);
		}
		return allOk;
	}

	/** For each event with listeners from this mod: the event's whole handler list. */
	private static Map<LedgerEvent, List<Object>> snapshot(String id) {
		Map<LedgerEvent, List<Object>> out = new IdentityHashMap<>();
		for (LedgerEvent e : EventLedger.events()) {
			boolean mine = EventLedger.entries(e).stream().anyMatch(en -> en.owner().equals(id));
			if (!mine) continue;
			synchronized (e.switchboard$lock()) {
				out.put(e, List.of(e.switchboard$handlers()));
			}
		}
		return out;
	}

	private static Map<LedgerEvent, Object> invokers(Iterable<LedgerEvent> events) {
		Map<LedgerEvent, Object> out = new IdentityHashMap<>();
		for (LedgerEvent e : events) out.put(e, invoker(e));
		return out;
	}

	private static Object invoker(LedgerEvent e) {
		return ((net.fabricmc.fabric.api.event.Event<?>) e).invoker();
	}

	private static boolean sameOrder(List<Object> a, List<Object> b) {
		if (b == null || a.size() != b.size()) return false;
		for (int i = 0; i < a.size(); i++) if (a.get(i) != b.get(i)) return false;
		return true;
	}
}
