package dev.cryo.switchboard.core;

import dev.cryo.switchboard.api.ChatListener;
import dev.cryo.switchboard.api.HudListener;
import dev.cryo.switchboard.api.ModuleContext;
import dev.cryo.switchboard.api.ModuleSettings;
import dev.cryo.switchboard.api.TooltipListener;
import java.util.Objects;

/**
 * One per enable. Every registration is filed under the module's id on the {@link HookBus}; after
 * disable the context is closed, so a module that kept a reference to it can't sneak hooks back in.
 */
final class ContextImpl implements ModuleContext {
	private final String id;
	private final HookBus bus;
	private final Host host;
	private final ModuleSettings settings;
	private volatile boolean open = true;

	ContextImpl(String id, HookBus bus, Host host, ModuleSettings settings) {
		this.id = id;
		this.bus = bus;
		this.host = host;
		this.settings = settings;
	}

	void close() {
		open = false;
	}

	private void check() {
		if (!open) throw new IllegalStateException("module " + id + " is disabled; its context is closed");
	}

	@Override
	public String id() {
		return id;
	}

	@Override
	public void onHud(HudListener listener) {
		check();
		bus.hud.add(id, Objects.requireNonNull(listener));
	}

	@Override
	public void onChat(ChatListener listener) {
		check();
		bus.chat.add(id, Objects.requireNonNull(listener));
	}

	@Override
	public void onTooltip(TooltipListener listener) {
		check();
		bus.tooltip.add(id, Objects.requireNonNull(listener));
	}

	@Override
	public void onTick(Runnable listener) {
		check();
		bus.tick.add(id, Objects.requireNonNull(listener));
	}

	@Override
	public void onKey(int slot, Runnable listener) {
		check();
		bus.key(slot).add(id, Objects.requireNonNull(listener));
	}

	@Override
	public void print(String message) {
		if (open) host.print(id, String.valueOf(message));
	}

	@Override
	public void log(String message) {
		host.log("[" + id + "] " + message);
	}

	@Override
	public ModuleSettings settings() {
		return settings;
	}

	@Override
	public String server() {
		return host.server();
	}
}
