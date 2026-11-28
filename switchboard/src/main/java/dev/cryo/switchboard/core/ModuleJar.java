package dev.cryo.switchboard.core;

import dev.cryo.switchboard.security.Crypto;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * A module jar read fully into memory. The bytes that are hashed and signature-checked are the
 * same bytes that get defined as classes, so swapping the file on disk after the check changes
 * nothing, and the file is never held open (Windows can't lock it).
 */
public record ModuleJar(Path path, byte[] bytes, String sha256, String manifestText, Map<String, byte[]> classes) {
	static final long MAX_JAR_BYTES = 8L << 20;
	static final long MAX_UNPACKED_BYTES = 32L << 20;
	static final int MAX_ENTRIES = 4000;

	public static ModuleJar read(Path path) throws IOException {
		if (Files.size(path) > MAX_JAR_BYTES) throw new IOException("jar is larger than 8 MB");
		byte[] bytes = Files.readAllBytes(path);
		String manifest = null;
		Map<String, byte[]> classes = new LinkedHashMap<>();
		long unpacked = 0;
		int entries = 0;
		try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
			for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
				if (++entries > MAX_ENTRIES) throw new IOException("jar has too many entries");
				String name = e.getName();
				if (name.contains("..") || name.startsWith("/") || name.contains("\\")) throw new IOException("bad entry name " + name);
				if (e.isDirectory()) continue;
				byte[] data = readCapped(zip, MAX_UNPACKED_BYTES - unpacked);
				unpacked += data.length;
				if (name.equals(ModuleManifest.FILE)) {
					manifest = new String(data, StandardCharsets.UTF_8);
				} else if (name.endsWith(".class")) {
					if (name.startsWith("META-INF/")) throw new IOException("multi-release or META-INF classes are not supported: " + name);
					if (name.equals("module-info.class")) continue;
					String binary = name.substring(0, name.length() - ".class".length()).replace('/', '.');
					classes.put(binary, data);
				}
				// Other resources are ignored: modules get assets through the API, not the classpath.
			}
		}
		if (manifest == null) throw new IOException("no " + ModuleManifest.FILE + " in jar");
		return new ModuleJar(path, bytes, Crypto.sha256(bytes), manifest, classes);
	}

	private static byte[] readCapped(ZipInputStream in, long budget) throws IOException {
		byte[] data = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, budget + 1));
		if (data.length > budget) throw new IOException("jar unpacks to more than 32 MB");
		return data;
	}
}
