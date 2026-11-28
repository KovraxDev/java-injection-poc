package dev.cryo.switchboard.core;

/** Outcome of a module operation, with a message fit to show the player. */
public record Result(boolean ok, String message) {
	public static Result ok(String message) {
		return new Result(true, message);
	}

	public static Result fail(String message) {
		return new Result(false, message);
	}
}
