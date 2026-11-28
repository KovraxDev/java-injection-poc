package dev.cryo.switchboard.core;

/** What the core needs from the game. The real one talks to Minecraft; tests use a fake. */
public interface Host {
	/** A module's line in the player's own chat. */
	void print(String moduleId, String message);

	/** A message from Switchboard itself to the player. */
	void notify(String message);

	void log(String message);

	/** The current server address, or "" when not on a server. */
	String server();
}
