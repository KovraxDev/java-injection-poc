package dev.cryo.switchboard.api;

@FunctionalInterface
public interface ChatListener {
	/** @return true to keep showing the line, false to hide it on this client */
	boolean onChat(String plainText);
}
