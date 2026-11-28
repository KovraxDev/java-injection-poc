package dev.cryo.switchboard;

import dev.cryo.switchboard.api.HudCanvas;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/** The HUD for one frame. Modules only ever see the {@link HudCanvas} interface. */
final class McCanvas implements HudCanvas {
	private final GuiGraphicsExtractor g;
	private final Font font;

	McCanvas(GuiGraphicsExtractor g, Font font) {
		this.g = g;
		this.font = font;
	}

	@Override
	public void text(String text, int x, int y, int argb) {
		g.text(font, text, x, y, argb, true);
	}

	@Override
	public int textWidth(String text) {
		return font.width(text);
	}

	@Override
	public int width() {
		return g.guiWidth();
	}

	@Override
	public int height() {
		return g.guiHeight();
	}
}
