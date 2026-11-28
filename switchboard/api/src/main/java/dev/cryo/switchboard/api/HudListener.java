package dev.cryo.switchboard.api;

@FunctionalInterface
public interface HudListener {
	void render(HudCanvas canvas);
}
