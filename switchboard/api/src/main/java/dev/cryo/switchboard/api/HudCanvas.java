package dev.cryo.switchboard.api;

/** A thin drawing surface over the HUD, in GUI-scaled pixels. */
public interface HudCanvas {
	/** Draws text with a drop shadow. Colour is 0xAARRGGBB; § codes are supported. */
	void text(String text, int x, int y, int argb);

	int textWidth(String text);

	int width();

	int height();
}
