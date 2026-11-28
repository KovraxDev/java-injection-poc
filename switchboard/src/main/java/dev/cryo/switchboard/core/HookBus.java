package dev.cryo.switchboard.core;

import dev.cryo.switchboard.api.ChatListener;
import dev.cryo.switchboard.api.HudCanvas;
import dev.cryo.switchboard.api.HudListener;
import dev.cryo.switchboard.api.TooltipListener;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The core's own dispatcher. The game-side events (Fabric API callbacks, and mixins if a hook ever
 * needs one) are registered once at startup and fan out to here; unlike Fabric's events, entries
 * here can be removed, by owner, which is what makes disabling a module total.
 *
 * <p>Every call into module code is wrapped: a module that throws is reported to the fault handler
 * (which disables it) and the frame, tick or chat line carries on for everyone else.
 */
public final class HookBus {
	public static final int KEY_SLOTS = 4;

	public final Hook<HudListener> hud = new Hook<>();
	public final Hook<ChatListener> chat = new Hook<>();
	public final Hook<TooltipListener> tooltip = new Hook<>();
	public final Hook<Runnable> tick = new Hook<>();
	private final List<Hook<Runnable>> keys = List.of(new Hook<>(), new Hook<>(), new Hook<>(), new Hook<>());
	private volatile BiConsumer<String, Throwable> faultHandler = (owner, t) -> {};

	public void setFaultHandler(BiConsumer<String, Throwable> handler) {
		this.faultHandler = handler;
	}

	public Hook<Runnable> key(int slot) {
		if (slot < 1 || slot > KEY_SLOTS) throw new IllegalArgumentException("key slot must be 1-" + KEY_SLOTS);
		return keys.get(slot - 1);
	}

	public void removeOwner(String owner) {
		hud.removeOwner(owner);
		chat.removeOwner(owner);
		tooltip.removeOwner(owner);
		tick.removeOwner(owner);
		for (Hook<Runnable> k : keys) k.removeOwner(owner);
	}

	/** How many listeners an owner still has anywhere (0 after a clean disable). */
	public int count(String owner) {
		int n = hud.count(owner) + chat.count(owner) + tooltip.count(owner) + tick.count(owner);
		for (Hook<Runnable> k : keys) n += k.count(owner);
		return n;
	}

	public void fireHud(HudCanvas canvas) {
		hud.each(l -> l.render(canvas));
	}

	/** @return false if any module wants the line hidden */
	public boolean fireChat(String text) {
		boolean[] keep = {true};
		chat.each(l -> {
			if (!l.onChat(text)) keep[0] = false;
		});
		return keep[0];
	}

	public void fireTooltip(String itemName, List<String> lines, List<String> add) {
		tooltip.each(l -> l.onTooltip(itemName, lines, add));
	}

	public void fireTick() {
		tick.each(Runnable::run);
	}

	public void fireKey(int slot) {
		key(slot).each(Runnable::run);
	}

	public final class Hook<T> {
		private record Entry<T>(String owner, T listener) {}

		private final CopyOnWriteArrayList<Entry<T>> entries = new CopyOnWriteArrayList<>();

		public void add(String owner, T listener) {
			entries.add(new Entry<>(owner, listener));
		}

		public void removeOwner(String owner) {
			entries.removeIf(e -> e.owner().equals(owner));
		}

		public int count(String owner) {
			return (int) entries.stream().filter(e -> e.owner().equals(owner)).count();
		}

		public boolean isEmpty() {
			return entries.isEmpty();
		}

		void each(Consumer<T> action) {
			for (Entry<T> e : entries) {
				try {
					action.accept(e.listener());
				} catch (Throwable t) {
					if (t instanceof VirtualMachineError vme) throw vme;
					faultHandler.accept(e.owner(), t);
				}
			}
		}
	}
}
