package dev.cryo.switchboard.core;

import dev.cryo.switchboard.security.Crypto;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/** Compiles small module sources at test time and packs them into signed jars. */
final class TestJars {
	private TestJars() {}

	static KeyPair keys() throws Exception {
		return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
	}

	static String manifest(String id, String main, String allowedOn) {
		return "id=" + id + "\nname=" + id + "\nversion=1\nmain=" + main + "\n" + (allowedOn == null ? "" : "allowedOn=" + allowedOn + "\n");
	}

	/** @param sources binary class name to Java source */
	static Path jar(Path dir, String file, String manifest, Map<String, String> sources) throws IOException {
		Path src = Files.createTempDirectory(dir, "src"), out = Files.createTempDirectory(dir, "out");
		List<String> args = new ArrayList<>(List.of("--release", "25", "-proc:none", "-classpath", System.getProperty("java.class.path"), "-d", out.toString()));
		for (var e : sources.entrySet()) {
			Path f = src.resolve(e.getKey().replace('.', '/') + ".java");
			Files.createDirectories(f.getParent());
			Files.writeString(f, e.getValue());
			args.add(f.toString());
		}
		JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
		if (javac.run(null, null, System.err, args.toArray(String[]::new)) != 0) throw new IllegalStateException("test module failed to compile");
		Path jar = dir.resolve(file);
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar)); Stream<Path> files = Files.walk(out)) {
			zip.putNextEntry(new ZipEntry(ModuleManifest.FILE));
			zip.write(manifest.getBytes(StandardCharsets.UTF_8));
			for (Path p : files.filter(Files::isRegularFile).sorted().toList()) {
				zip.putNextEntry(new ZipEntry(out.relativize(p).toString().replace('\\', '/')));
				try (OutputStream ignored = null) {
					zip.write(Files.readAllBytes(p));
				}
			}
		}
		return jar;
	}

	static void sign(PrivateKey key, Path jar) throws Exception {
		byte[] sig = Crypto.sign(key, Files.readAllBytes(jar));
		Files.writeString(jar.resolveSibling(jar.getFileName() + ".sig"), Base64.getEncoder().encodeToString(sig));
	}

	/** A well-behaved module using every hook, lambdas and string concatenation. */
	static final String GOOD = """
			package t.good;
			import dev.cryo.switchboard.api.*;
			public final class Good implements SwitchboardModule {
				private int ticks;
				public void enable(ModuleContext c) {
					c.onHud(x -> x.text("hi " + c.id() + " " + ticks, 1, 2, 3));
					c.onChat(s -> !s.contains("hide me"));
					c.onTick(() -> ticks++);
					c.onTooltip((n, l, a) -> a.add("tip for " + n));
					c.onKey(1, () -> c.print("key"));
				}
			}
			""";

	static String goodSource(String pkg) {
		return GOOD.replace("package t.good;", "package " + pkg + ";");
	}
}
