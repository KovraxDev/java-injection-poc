package dev.cryo.switchboard.builtin;

import dev.cryo.switchboard.api.SwitchboardModule;
import dev.cryo.switchboard.api.ModuleContext;
import dev.cryo.switchboard.core.ModuleManifest;
import java.util.Set;

/**
 * Built-in demo with no {@code allowedOn}: turn it on in singleplayer, join Hypixel, and watch it
 * switch itself off (and back on when you leave).
 */
public final class PolicyDemoModule implements SwitchboardModule {
	public static final ModuleManifest MANIFEST = new ModuleManifest("policy-demo", "Policy demo", "1.0", PolicyDemoModule.class.getName(), Set.of());

	@Override
	public void enable(ModuleContext ctx) {
		ctx.onHud(c -> {
			String s = "policy-demo is running (not tagged for any server)";
			c.text(s, c.width() - c.textWidth(s) - 4, 4, 0xFFFF7F7F);
		});
	}
}
