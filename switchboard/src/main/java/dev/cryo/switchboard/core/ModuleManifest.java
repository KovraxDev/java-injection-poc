package dev.cryo.switchboard.core;

import java.io.IOException;
import java.io.StringReader;
import java.util.Arrays;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * A module's {@code switchboard-module.properties}:
 * <pre>
 * id=hello                      lowercase letters, digits, - and _ (max 32)
 * name=Hello Module
 * version=1.0.0
 * main=dev.example.hello.HelloModule
 * allowedOn=hypixel             server tags this module may stay enabled on (comma-separated)
 * </pre>
 * A module with no {@code allowedOn} is switched off on every server that has a policy tag.
 */
public record ModuleManifest(String id, String name, String version, String main, Set<String> allowedOn) {
	public static final String FILE = "switchboard-module.properties";
	private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,32}");

	public ModuleManifest {
		if (id == null || !ID.matcher(id).matches()) throw new IllegalArgumentException("bad module id: " + id);
		if (name == null || name.isBlank()) name = id;
		if (version == null || version.isBlank()) version = "0";
		allowedOn = Set.copyOf(allowedOn);
	}

	public static ModuleManifest parse(String text) throws IOException {
		Properties p = new Properties();
		p.load(new StringReader(text));
		String main = p.getProperty("main");
		if (main == null || main.isBlank()) throw new IOException("manifest has no main class");
		return new ModuleManifest(p.getProperty("id"), p.getProperty("name"), p.getProperty("version"), main.trim(),
				tags(p.getProperty("allowedOn", "")));
	}

	public static Set<String> tags(String csv) {
		return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
	}

	public boolean allowedOn(String tag) {
		return tag == null || allowedOn.contains(tag);
	}
}
