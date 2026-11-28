package dev.cryo.switchboard.builtin;

import dev.cryo.switchboard.api.SwitchboardModule;
import dev.cryo.switchboard.api.ModuleContext;
import dev.cryo.switchboard.core.ModuleManifest;
import dev.cryo.switchboard.core.ServerPolicy;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Built-in demo: hides Hypixel's periodic Watchdog announcement block in your own chat. A pure
 * client-side chat tool: nothing is sent, and the lines still arrive.
 */
public final class WatchdogFilterModule implements SwitchboardModule {
	public static final ModuleManifest MANIFEST = new ModuleManifest("watchdog-filter", "Watchdog announcement filter", "1.0",
			WatchdogFilterModule.class.getName(), Set.of(ServerPolicy.HYPIXEL));
	private static final Pattern DEFAULT = Pattern.compile(
			"^\\[WATCHDOG ANNOUNCEMENT]$|^Watchdog has banned [\\d,]+ players in the last 7 days\\.$"
					+ "|^Staff have banned an additional [\\d,]+ in the last 7 days\\.$|^Blacklisted modifications are a bannable offense!$");
	private ModuleContext ctx;
	private int hidden;

	@Override
	public void enable(ModuleContext ctx) {
		this.ctx = ctx;
		String custom = ctx.settings().get("pattern", "");
		Pattern p = custom.isBlank() ? DEFAULT : Pattern.compile(custom);
		ctx.onChat(line -> {
			if (!p.matcher(line.strip()).find()) return true;
			hidden++;
			return false;
		});
	}

	@Override
	public void disable() {
		if (hidden > 0) ctx.print("hid " + hidden + " line(s) this time");
	}
}
