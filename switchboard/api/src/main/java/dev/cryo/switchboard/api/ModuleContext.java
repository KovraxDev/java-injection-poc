package dev.cryo.switchboard.api;

/** What a module may do. Every registration is owned by the module and undone when it is disabled. */
public interface ModuleContext {
	/** This module's id from its manifest. */
	String id();

	/** Draw on the HUD every frame. */
	void onHud(HudListener listener);

	/** See incoming game/system chat lines (plain text); return false to hide the line on your screen. */
	void onChat(ChatListener listener);

	/** Add lines to item tooltips. */
	void onTooltip(TooltipListener listener);

	/** Run at the end of every client tick. */
	void onTick(Runnable listener);

	/** Run when the player presses one of the core's shared module keys (slots 1-4, bound in Controls). */
	void onKey(int slot, Runnable listener);

	/** Print a line in the player's own chat. Never sent to the server. */
	void print(String message);

	/** Write to the game log, tagged with this module's id. */
	void log(String message);

	/** This module's saved settings. */
	ModuleSettings settings();

	/** The server address the player is on, or "" in singleplayer or the menus. */
	String server();
}
