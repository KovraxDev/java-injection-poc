package dev.cryo.switchboard.realmods;

import java.net.URL;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;

/**
 * Works out which mod a piece of code belongs to.
 *
 * <p>The main route is the class's code source: every mod jar (or dev output folder) is a path,
 * and Fabric Loader knows which mod each path belongs to. Lambdas and method references are hidden
 * classes defined as nestmates of the class that wrote them, so their nest host is used. If the
 * code source doesn't match a known path (nested jars loaded from memory, odd launchers), the class
 * file is looked up in each mod's own files instead.
 *
 * <p>Mods bundled inside another mod's jar count as that outer mod. Muting Skyblocker should
 * also mute the library it ships for itself; it should not mute Fabric API.
 */
public final class Owners {
	public static final String UNKNOWN = "unknown";

	/** Never muted: the game, the loader, Fabric API, language adapters, and Switchboard itself. */
	private static final Set<String> PROTECTED = Set.of(
			"minecraft", "java", "fabricloader", "mixinextras", "fabric", "fabric-api",
			"fabric-language-kotlin", "switchboard", UNKNOWN);

	private static volatile Function<Class<?>, String> resolver = Owners::resolve;
	private static volatile Map<Path, String> byPath;

	private static final ClassValue<String> CACHE = new ClassValue<>() {
		@Override
		protected String computeValue(Class<?> type) {
			return resolver.apply(type);
		}
	};

	private Owners() {}

	public static boolean mutable(String modId) {
		return modId != null && !PROTECTED.contains(modId) && !modId.startsWith("fabric-");
	}

	/** The mod that defined this class, or {@link #UNKNOWN}. */
	public static String ofClass(Class<?> type) {
		return testResolver != null ? testResolver.apply(type) : CACHE.get(type);
	}

	/**
	 * The mod a listener belongs to. If its class doesn't say (a JDK class, for example a composed
	 * {@code Consumer}), the mod that called into the registration is used instead.
	 */
	public static String ofListener(Object listener) {
		String owner = ofClass(listener.getClass());
		if (owner.equals(UNKNOWN) || owner.equals("java") || owner.equals("minecraft")) return caller();
		return owner;
	}

	/** The first mod on the current stack that isn't protected (the one doing the registering). */
	public static String caller() {
		return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
				.map(f -> ofClass(f.getDeclaringClass()))
				.filter(Owners::mutable)
				.findFirst()
				.orElse(UNKNOWN));
	}

	// Tests swap the resolver out, since there are no real mod jars in a unit test. A separate field
	// rather than the ClassValue, so a test's answers never get cached for the real run.
	private static volatile Function<Class<?>, String> testResolver;

	public static void setResolverForTests(Function<Class<?>, String> r) {
		testResolver = r;
	}

	// ---------------------------------------------------------------- the real lookup

	private static String resolve(Class<?> type) {
		Class<?> host = type;
		try {
			host = type.getNestHost();
		} catch (LinkageError | SecurityException ignored) {
			// fall back to the class itself
		}
		ClassLoader loader = host.getClassLoader();
		if (loader == null || loader == ClassLoader.getPlatformClassLoader()) return "java";

		Path path = codeSourcePath(host);
		if (path != null) {
			String id = paths().get(path);
			if (id != null) return id;
		}
		String resource = host.getName().replace('.', '/') + ".class";
		for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
			if (mod.findPath(resource).isPresent()) return topLevel(mod).getMetadata().getId();
		}
		return UNKNOWN;
	}

	private static Path codeSourcePath(Class<?> type) {
		try {
			CodeSource cs = type.getProtectionDomain().getCodeSource();
			URL url = cs == null ? null : cs.getLocation();
			if (url == null || !"file".equals(url.getProtocol())) return null;
			return normal(Path.of(url.toURI()));
		} catch (Exception e) {
			return null;
		}
	}

	private static Map<Path, String> paths() {
		Map<Path, String> map = byPath;
		if (map != null) return map;
		map = new HashMap<>();
		for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
			ModOrigin origin = mod.getOrigin();
			if (origin.getKind() != ModOrigin.Kind.PATH) continue;
			String id = topLevel(mod).getMetadata().getId();
			for (Path p : origin.getPaths()) map.putIfAbsent(normal(p), id);
		}
		byPath = map;
		return map;
	}

	static ModContainer topLevel(ModContainer mod) {
		for (Optional<ModContainer> parent; (parent = mod.getContainingMod()).isPresent(); ) mod = parent.get();
		return mod;
	}

	private static Path normal(Path p) {
		return p.toAbsolutePath().normalize();
	}
}
