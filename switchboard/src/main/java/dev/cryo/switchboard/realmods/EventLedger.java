package dev.cryo.switchboard.realmods;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Function;
import net.minecraft.resources.Identifier;

/**
 * Records who registered each listener on every Fabric event, and takes a muted mod's listeners
 * out of the event (and puts them back) without touching anyone else's.
 *
 * <p>The list of registrations lives on the event itself, so short-lived events (Fabric makes new
 * screen events for every screen that opens) are collected along with their listeners. This class
 * only keeps a weak set of the events that have at least one listener from a mutable mod.
 *
 * <p>Muting doesn't remove entries from the record. Each refresh rebuilds every phase from the
 * record in registration order, skipping muted owners, so unmuting puts a listener back exactly
 * where it was.
 */
public final class EventLedger {
	/** One registration. The event keeps these in the order they happened. */
	public record Entry(Identifier phase, Object listener, String owner) {}

	private static final Set<LedgerEvent> EVENTS = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

	/** Swapped in tests. */
	static volatile Function<Object, String> ownerOf = Owners::ofListener;

	private EventLedger() {}

	/** Called by the mixin after {@code ArrayBackedEvent.register} has added the listener. */
	public static void registered(LedgerEvent event, Identifier phase, Object listener) {
		String owner;
		try {
			owner = ownerOf.apply(listener);
		} catch (RuntimeException | LinkageError e) {
			owner = Owners.UNKNOWN;
		}
		synchronized (event.switchboard$lock()) {
			event.switchboard$entries().add(new Entry(phase, listener, owner));
		}
		if (!Owners.mutable(owner)) return;
		EVENTS.add(event);
		// A muted mod can still register (screen events are registered every time a screen opens).
		// Keep the record, take the listener back out.
		if (Mutes.isMuted(owner)) refresh(event);
	}

	/** Rebuilds every event that has a listener from one of these mods. */
	public static int refresh(Set<String> owners) {
		int changed = 0;
		for (LedgerEvent e : events()) {
			if (hasAny(e, owners)) {
				refresh(e);
				changed++;
			}
		}
		return changed;
	}

	/** Rebuilds one event's phases and invoker from its record, leaving out muted mods. */
	public static void refresh(LedgerEvent event) {
		synchronized (event.switchboard$lock()) {
			List<Entry> entries = event.switchboard$entries();
			int total = 0;
			for (Object phase : event.switchboard$phases()) {
				Identifier id = event.switchboard$phaseId(phase);
				Object[] current = event.switchboard$listeners(phase);

				// Anything in the phase that the record doesn't know about stays, in front. That
				// shouldn't happen (every registration goes through register), but losing a listener
				// would be worse than reordering one.
				Map<Object, Integer> known = new IdentityHashMap<>();
				for (Entry en : entries) if (en.phase().equals(id)) known.merge(en.listener(), 1, Integer::sum);
				List<Object> out = new ArrayList<>(current.length);
				for (Object l : current) {
					Integer n = known.get(l);
					if (n == null || n == 0) out.add(l);
					else known.put(l, n - 1);
				}
				for (Entry en : entries) {
					if (en.phase().equals(id) && !Mutes.isMuted(en.owner())) out.add(en.listener());
				}

				Object[] next = (Object[]) Array.newInstance(current.getClass().getComponentType(), out.size());
				event.switchboard$setListeners(phase, out.toArray(next));
				total += next.length;
			}
			event.switchboard$rebuild(total);
		}
	}

	// ---------------------------------------------------------------- reading

	/** Events with at least one listener from a mutable mod. */
	public static List<LedgerEvent> events() {
		synchronized (EVENTS) {
			return new ArrayList<>(EVENTS);
		}
	}

	/** Listeners each mutable mod has registered, muted or not. */
	public static Map<String, Integer> counts() {
		Map<String, Integer> out = new LinkedHashMap<>();
		for (LedgerEvent e : events()) {
			for (Entry en : entries(e)) if (Owners.mutable(en.owner())) out.merge(en.owner(), 1, Integer::sum);
		}
		return out;
	}

	/** How many of this mod's listeners the events would call right now. */
	public static int active(String owner) {
		int n = 0;
		for (LedgerEvent e : events()) n += active(e, owner);
		return n;
	}

	/** How many of this mod's listeners this event would call right now. */
	public static int active(LedgerEvent e, String owner) {
		Object[] handlers;
		synchronized (e.switchboard$lock()) {
			handlers = e.switchboard$handlers();
		}
		Map<Object, Integer> live = new IdentityHashMap<>();
		for (Object h : handlers) live.merge(h, 1, Integer::sum);
		int n = 0;
		for (Entry en : entries(e)) {
			if (!en.owner().equals(owner)) continue;
			Integer c = live.get(en.listener());
			if (c != null && c > 0) {
				live.put(en.listener(), c - 1);
				n++;
			}
		}
		return n;
	}

	/** "ClientTickEvents.EndTick: dev.example.Foo$$Lambda" lines, for /sb inspect. */
	public static List<String> describe(String owner) {
		List<String> out = new ArrayList<>();
		for (LedgerEvent e : events()) {
			String type = eventName(e);
			for (Entry en : entries(e)) {
				if (!en.owner().equals(owner)) continue;
				String phase = en.phase().getPath().equals("default") ? "" : " [" + en.phase() + "]";
				out.add(type + phase + ": " + listenerName(en.listener()));
			}
		}
		Collections.sort(out);
		return out;
	}

	public static List<Entry> entries(LedgerEvent e) {
		synchronized (e.switchboard$lock()) {
			return List.copyOf(e.switchboard$entries());
		}
	}

	static String eventName(LedgerEvent e) {
		Class<?> type;
		synchronized (e.switchboard$lock()) {
			type = e.switchboard$handlers().getClass().getComponentType();
		}
		String name = type.getName();
		name = name.substring(name.lastIndexOf('.') + 1);
		return name.replace('$', '.');
	}

	static String listenerName(Object listener) {
		String name = listener.getClass().getName();
		int hidden = name.indexOf("$$Lambda");
		return hidden > 0 ? name.substring(0, hidden) + " (lambda)" : name;
	}

	private static boolean hasAny(LedgerEvent e, Set<String> owners) {
		for (Entry en : entries(e)) if (owners.contains(en.owner())) return true;
		return false;
	}
}
