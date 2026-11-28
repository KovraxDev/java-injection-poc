package dev.cryo.switchboard.security;

import java.util.List;
import java.util.Set;

/**
 * Which classes and methods module code may reference. Used twice: by the module classloader
 * (a class outside the policy can't be loaded at all) and by the bytecode scan before anything
 * is defined (so a bad jar fails as a whole, up front, with a readable reason).
 *
 * <p>This narrows what a module can reach; it is not a sandbox. Java has had no in-process
 * security boundary since the SecurityManager was removed, so signatures decide trust and this
 * policy makes review easier and accidents harder.
 */
public final class CodePolicy {
	private CodePolicy() {}

	/** Everything modules are meant to use from the core. */
	public static final String API_PACKAGE = "dev.cryo.switchboard.api.";

	private static final List<String> ALLOWED_PREFIXES = List.of(
			API_PACKAGE, "java.lang.", "java.util.", "java.time.", "java.text.", "java.math.");

	private static final List<String> BLOCKED_PREFIXES = List.of(
			"java.lang.reflect.", "java.lang.invoke.", "java.lang.foreign.", "java.lang.instrument.",
			"java.lang.management.", "java.lang.module.", "java.util.concurrent.", "java.util.jar.",
			"java.util.zip.", "java.util.logging.", "java.util.prefs.", "java.util.spi.");

	private static final Set<String> BLOCKED_CLASSES = Set.of(
			"java.lang.Runtime", "java.lang.ProcessBuilder", "java.lang.Process", "java.lang.ProcessHandle",
			"java.lang.System", "java.lang.Thread", "java.lang.ThreadGroup", "java.lang.ClassLoader",
			"java.lang.Module", "java.lang.ModuleLayer", "java.lang.StackWalker", "java.lang.InheritableThreadLocal",
			"java.lang.ThreadLocal", "java.lang.ScopedValue", "java.util.ServiceLoader", "java.util.Timer",
			"java.util.TimerTask");

	/** Needed by javac output itself (lambdas, string concatenation, records, pattern switches). */
	private static final Set<String> LANGUAGE_SUPPORT = Set.of(
			"java.lang.invoke.LambdaMetafactory", "java.lang.invoke.StringConcatFactory",
			"java.lang.invoke.MethodHandles$Lookup", "java.lang.invoke.MethodHandle", "java.lang.invoke.MethodType",
			"java.lang.invoke.CallSite", "java.lang.invoke.TypeDescriptor", "java.lang.invoke.TypeDescriptor$OfField",
			"java.lang.invoke.TypeDescriptor$OfMethod", "java.lang.runtime.ObjectMethods", "java.lang.runtime.SwitchBootstraps",
			// Thread-safe collections and atomics are fine; only executors and pools (new threads) are not.
			"java.util.concurrent.ConcurrentHashMap", "java.util.concurrent.ConcurrentLinkedQueue",
			"java.util.concurrent.CopyOnWriteArrayList", "java.util.concurrent.atomic.AtomicInteger",
			"java.util.concurrent.atomic.AtomicLong", "java.util.concurrent.atomic.AtomicBoolean",
			"java.util.concurrent.atomic.AtomicReference", "java.util.concurrent.TimeUnit");

	/** Reflection and class loading through methods on otherwise-allowed classes. */
	private static final Set<String> BLOCKED_METHODS = Set.of(
			"java.lang.Class#forName", "java.lang.Class#getClassLoader", "java.lang.Class#getProtectionDomain",
			"java.lang.Class#getDeclaredMethod", "java.lang.Class#getDeclaredMethods", "java.lang.Class#getMethod",
			"java.lang.Class#getMethods", "java.lang.Class#getDeclaredField", "java.lang.Class#getDeclaredFields",
			"java.lang.Class#getField", "java.lang.Class#getFields", "java.lang.Class#getDeclaredConstructor",
			"java.lang.Class#getDeclaredConstructors", "java.lang.Class#getConstructor", "java.lang.Class#getConstructors",
			"java.lang.Class#newInstance", "java.lang.Class#getResource", "java.lang.Class#getResourceAsStream",
			"java.lang.Class#getModule", "java.lang.invoke.MethodHandles$Lookup#findStatic",
			"java.lang.invoke.MethodHandles$Lookup#findVirtual", "java.lang.invoke.MethodHandles$Lookup#findConstructor",
			"java.lang.invoke.MethodHandles$Lookup#findGetter", "java.lang.invoke.MethodHandles$Lookup#findSetter",
			"java.lang.invoke.MethodHandles$Lookup#findStaticGetter", "java.lang.invoke.MethodHandles$Lookup#findStaticSetter",
			"java.lang.invoke.MethodHandles$Lookup#findSpecial", "java.lang.invoke.MethodHandles$Lookup#findClass",
			"java.lang.invoke.MethodHandles$Lookup#unreflect", "java.lang.invoke.MethodHandles$Lookup#in",
			"java.lang.invoke.MethodHandles$Lookup#defineClass", "java.lang.invoke.MethodHandles$Lookup#defineHiddenClass");

	/** @param binaryName e.g. {@code java.util.List} or {@code java.util.Map$Entry} */
	public static boolean allowsClass(String binaryName) {
		if (LANGUAGE_SUPPORT.contains(binaryName)) return true;
		if (BLOCKED_CLASSES.contains(binaryName)) return false;
		// Nested classes of a blocked class are blocked too (Thread$Builder, ProcessBuilder$Redirect...).
		int dollar = binaryName.indexOf('$');
		if (dollar > 0 && BLOCKED_CLASSES.contains(binaryName.substring(0, dollar))) return false;
		for (String p : BLOCKED_PREFIXES) if (binaryName.startsWith(p)) return false;
		for (String p : ALLOWED_PREFIXES) if (binaryName.startsWith(p)) return true;
		return false;
	}

	public static boolean allowsMethod(String ownerBinaryName, String method) {
		return !BLOCKED_METHODS.contains(ownerBinaryName + "#" + method);
	}

	private static final List<String> RESERVED_PACKAGES = List.of("java.", "javax.", "jdk.", "sun.", "com.sun.",
			"net.minecraft.", "com.mojang.", "net.fabricmc.", "org.spongepowered.", "org.objectweb.", "dev.cryo.switchboard.");

	/** Module classes may not pose as the JDK, the game, a loader or the core, or sit in the default package. */
	public static boolean allowsModulePackage(String binaryName) {
		for (String p : RESERVED_PACKAGES) if (binaryName.startsWith(p)) return false;
		return binaryName.contains(".");
	}
}
