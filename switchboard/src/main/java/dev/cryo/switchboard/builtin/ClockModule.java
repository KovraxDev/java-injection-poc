package dev.cryo.switchboard.builtin;

import dev.cryo.switchboard.api.SwitchboardModule;
import dev.cryo.switchboard.api.ModuleContext;
import dev.cryo.switchboard.core.ModuleManifest;
import dev.cryo.switchboard.core.ServerPolicy;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Set;

/** Built-in demo: a clock in the corner. Cosmetic HUD only, so it is tagged as fine on Hypixel. */
public final class ClockModule implements SwitchboardModule {
	public static final ModuleManifest MANIFEST = new ModuleManifest("clock", "Clock", "1.0", ClockModule.class.getName(), Set.of(ServerPolicy.HYPIXEL));
	private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

	@Override
	public void enable(ModuleContext ctx) {
		int x = ctx.settings().getInt("x", 4), y = ctx.settings().getInt("y", 4);
		ctx.onHud(c -> c.text(LocalTime.now().format(FMT), x, y, 0xFF7FD4FF));
	}
}
