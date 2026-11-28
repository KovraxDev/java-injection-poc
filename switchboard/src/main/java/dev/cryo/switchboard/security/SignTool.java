package dev.cryo.switchboard.security;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

/**
 * Command-line helper for module authors (run outside the game):
 * <pre>
 *   keygen  DIR NAME                     new Ed25519 key pair: NAME.key (keep secret) and NAME.pub
 *   sign    NAME.key MODULE.jar          writes MODULE.jar.sig
 *   hash    MODULE.jar                   prints the SHA-256 for allowlist.txt
 *   install NAME.key NAME.pub JAR CONFIG dev only: copy to CONFIG/modules, sign, trust the key
 * </pre>
 */
public final class SignTool {
	private SignTool() {}

	public static void main(String[] args) throws Exception {
		if (args.length == 0) {
			System.err.println("usage: keygen DIR NAME | sign KEY JAR | hash JAR | install KEY PUB JAR CONFIGDIR");
			System.exit(2);
		}
		switch (args[0]) {
			case "keygen" -> keygen(Path.of(args[1]), args[2]);
			case "sign" -> System.out.println("wrote " + sign(Path.of(args[1]), Path.of(args[2])));
			case "hash" -> System.out.println(Crypto.sha256(Files.readAllBytes(Path.of(args[1]))));
			case "install" -> install(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]), Path.of(args[4]));
			default -> throw new IllegalArgumentException("unknown command " + args[0]);
		}
	}

	public static void keygen(Path dir, String name) throws Exception {
		KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
		Files.createDirectories(dir);
		Files.writeString(dir.resolve(name + ".key"), Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded()));
		Files.writeString(dir.resolve(name + ".pub"), Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()));
		System.out.println("wrote " + dir.resolve(name + ".key") + " and " + name + ".pub");
	}

	public static Path sign(Path key, Path jar) throws Exception {
		byte[] sig = Crypto.sign(Crypto.privateKey(Files.readString(key)), Files.readAllBytes(jar));
		Path out = jar.resolveSibling(jar.getFileName() + ".sig");
		Files.writeString(out, Base64.getEncoder().encodeToString(sig));
		return out;
	}

	public static void install(Path key, Path pub, Path jar, Path configDir) throws Exception {
		Path modules = configDir.resolve("modules");
		Files.createDirectories(modules);
		Path target = modules.resolve(jar.getFileName());
		Files.copy(jar, target, StandardCopyOption.REPLACE_EXISTING);
		sign(key, target);
		String name = pub.getFileName().toString().replace(".pub", "");
		String line = name + " " + Files.readString(pub).trim();
		Path trusted = configDir.resolve("trusted-keys.txt");
		String existing = Files.isRegularFile(trusted) ? Files.readString(trusted, StandardCharsets.UTF_8) : "";
		if (!existing.contains(line)) {
			String sep = existing.isEmpty() || existing.endsWith("\n") ? "" : "\n";
			Files.writeString(trusted, existing + sep + line + "\n", StandardCharsets.UTF_8);
		}
		System.out.println("installed " + target + " (sha256 " + Crypto.sha256(Files.readAllBytes(target)) + ")");
	}
}
