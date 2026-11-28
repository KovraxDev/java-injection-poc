package dev.cryo.switchboard.api;

/** String key/value settings, saved per module by the core. */
public interface ModuleSettings {
	String get(String key, String fallback);

	void set(String key, String value);

	default int getInt(String key, int fallback) {
		try {
			return Integer.parseInt(get(key, Integer.toString(fallback)));
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	default boolean getBool(String key, boolean fallback) {
		return Boolean.parseBoolean(get(key, Boolean.toString(fallback)));
	}
}
