package dev.cryo.switchboard.core;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * state.properties is shared: modules keep {@code enabled} there and real mods keep
 * {@code mutedMods}. Each writer reads the file first and changes only its own key.
 */
public final class StateFile {
	private StateFile() {}

	public static Properties read(Path file) {
		Properties p = new Properties();
		if (!Files.isRegularFile(file)) return p;
		try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			p.load(r);
		} catch (IOException e) {
			// unreadable: start from nothing, as if it were missing
		}
		return p;
	}

	public static synchronized void put(Path file, String key, String value) throws IOException {
		Properties p = read(file);
		p.setProperty(key, value);
		Files.createDirectories(file.getParent());
		try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
			p.store(w, "Switchboard state: enabled = modules switched on, mutedMods = real mods the player muted");
		}
	}
}
