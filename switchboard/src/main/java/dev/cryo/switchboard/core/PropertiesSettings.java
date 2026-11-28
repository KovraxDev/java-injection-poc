package dev.cryo.switchboard.core;

import dev.cryo.switchboard.api.ModuleSettings;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** A module's settings in {@code config/switchboard/settings/<id>.properties}, saved on every change. */
final class PropertiesSettings implements ModuleSettings {
	private final Path file;
	private final Properties props = new Properties();

	PropertiesSettings(Path file) {
		this.file = file;
		if (Files.isRegularFile(file)) {
			try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				props.load(r);
			} catch (IOException ignored) {
				// Unreadable settings fall back to each module's defaults.
			}
		}
	}

	@Override
	public synchronized String get(String key, String fallback) {
		return props.getProperty(key, fallback);
	}

	@Override
	public synchronized void set(String key, String value) {
		props.setProperty(key, value);
		try {
			Files.createDirectories(file.getParent());
			try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				props.store(w, null);
			}
		} catch (IOException ignored) {
			// Kept in memory for this session.
		}
	}
}
