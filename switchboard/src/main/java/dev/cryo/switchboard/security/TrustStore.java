package dev.cryo.switchboard.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Who may ship modules, and (optionally) exactly which builds.
 *
 * <ul>
 *   <li>{@code trusted-keys.txt}: one {@code name base64-X509-Ed25519-public-key} per line. A jar must
 *       have a {@code .sig} next to it made by one of these keys.</li>
 *   <li>{@code allowlist.txt}: optional; one {@code sha256 [comment]} per line. If it lists anything,
 *       only those exact jars load, even when correctly signed.</li>
 * </ul>
 * Both files are edited by hand on purpose: nothing in the game can add a key or a hash.
 */
public final class TrustStore {
	private final Map<String, PublicKey> keys;
	private final Set<String> allowlist;

	public TrustStore(Map<String, PublicKey> keys, Set<String> allowlist) {
		this.keys = Map.copyOf(keys);
		this.allowlist = Set.copyOf(allowlist);
	}

	public static TrustStore load(Path dir) throws IOException {
		Map<String, PublicKey> keys = new LinkedHashMap<>();
		for (String line : lines(dir.resolve("trusted-keys.txt"))) {
			String[] parts = line.split("\\s+", 2);
			if (parts.length != 2) continue;
			try {
				keys.put(parts[0], Crypto.publicKey(parts[1]));
			} catch (Exception e) {
				// A bad line is skipped, never trusted.
			}
		}
		Set<String> allow = new LinkedHashSet<>();
		for (String line : lines(dir.resolve("allowlist.txt"))) allow.add(line.split("\\s+", 2)[0].toLowerCase(Locale.ROOT));
		return new TrustStore(keys, allow);
	}

	private static List<String> lines(Path file) throws IOException {
		if (!Files.isRegularFile(file)) return List.of();
		return Files.readAllLines(file, StandardCharsets.UTF_8).stream().map(String::trim)
				.filter(l -> !l.isEmpty() && !l.startsWith("#")).toList();
	}

	/** @return the name of the trusted key that signed these exact bytes, if any did */
	public Optional<String> signer(byte[] jarBytes, byte[] sigFile) {
		byte[] sig;
		try {
			sig = Base64.getDecoder().decode(new String(sigFile, StandardCharsets.US_ASCII).trim());
		} catch (IllegalArgumentException e) {
			return Optional.empty();
		}
		for (var e : keys.entrySet()) {
			if (Crypto.verify(e.getValue(), jarBytes, sig)) return Optional.of(e.getKey());
		}
		return Optional.empty();
	}

	public boolean allowlistActive() {
		return !allowlist.isEmpty();
	}

	public boolean allowlisted(String sha256) {
		return allowlist.isEmpty() || allowlist.contains(sha256);
	}

	public int keyCount() {
		return keys.size();
	}
}
