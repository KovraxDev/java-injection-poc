package dev.example.hello;

import dev.cryo.switchboard.api.SwitchboardModule;
import dev.cryo.switchboard.api.ModuleContext;

/**
 * An external module, built as its own jar against the Switchboard API only. Load it in-game with
 * {@code /sb load hello-module-1.0.0.jar}, then {@code /sb enable hello}; edit it, rebuild with
 * {@code ./gradlew installExampleModule}, and {@code /sb reload hello} picks up the new build.
 */
public final class HelloModule implements SwitchboardModule {
	private ModuleContext ctx;
	private int chatLines;
	private int ticks;

	@Override
	public void enable(ModuleContext ctx) {
		this.ctx = ctx;
		ctx.onTick(() -> ticks++);
		ctx.onChat(line -> {
			chatLines++;
			return true;
		});
		ctx.onHud(c -> c.text("§dhello §7v1.0.0 §8| §7chat lines seen: §f" + chatLines + " §8| §7on for §f" + ticks / 20 + "s", 4, 16, 0xFFFFFFFF));
		ctx.onTooltip((name, lines, add) -> add.add("§d[hello] §7seen by an external module"));
		ctx.onKey(1, () -> ctx.print("hello from key slot 1 after " + ticks / 20 + "s"));
		ctx.print("enabled");
	}

	@Override
	public void disable() {
		ctx.print("disabled after " + ticks / 20 + "s and " + chatLines + " chat lines");
	}
}
