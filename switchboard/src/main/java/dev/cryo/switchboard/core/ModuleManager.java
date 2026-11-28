package dev.cryo.switchboard.core;

import dev.cryo.switchboard.api.SwitchboardModule;
import dev.cryo.switchboard.audit.AuditLog;
import dev.cryo.switchboard.security.BytecodeScanner;
import dev.cryo.switchboard.security.TrustStore;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Owns every module and the order things happen in:
 * <pre>
 * load:    read jar into memory -> signature by a trusted key -> allowlist -> manifest -> bytecode scan
 *          -> define in its own classloader -> check main class   (each step audited; any failure stops)
 * enable:  server policy -> new context -> module.enable(ctx)
 * disable: module.disable() -> close context -> remove every hook it owns
 * unload:  disable -> forget the loader -> watch it get garbage collected (or report a leak)
 * </pre>
 * Everything here runs on the client thread. Commands and faults go through {@link #request}, and
 * the game calls {@link #safePoint} at the end of each client tick, so a module is never switched
 * mid-frame or halfway through handling a packet.
 */
public final class ModuleManager {
	/** Ticks after an unload before the first leak check (2 s), and the give-up point (20 s). */
	static final int LEAK_FIRST_CHECK = 40, LEAK_GIVE_UP = 400;

	private final Host host;
	private final HookBus bus;
	private final AuditLog audit;
	private final TrustStore trust;
	private final Path modulesDir, settingsDir, stateFile;
	private final ClassLoader apiLoader;
	private final Map<String, LoadedModule> modules = new LinkedHashMap<>();
	private final Map<String, PropertiesSettings> settings = new LinkedHashMap<>();
	private final Set<String> wanted = new LinkedHashSet<>();
	private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
	private final List<PendingUnload> pending = new ArrayList<>();
	private String serverTag;

	private static final class PendingUnload {
		final String id;
		final WeakReference<ClassLoader> loader;
		int age;

		PendingUnload(String id, ClassLoader loader) {
			this.id = id;
			this.loader = new WeakReference<>(loader);
		}
	}

	/**
	 * @param configDir holds modules/, settings/, state.properties (trust files are read by the caller)
	 * @param apiLoader the loader module classes resolve the API and JDK through (the core's own)
	 */
	public ModuleManager(Host host, HookBus bus, AuditLog audit, TrustStore trust, Path configDir, ClassLoader apiLoader) {
		this.host = host;
		this.bus = bus;
		this.audit = audit;
		this.trust = trust;
		this.modulesDir = configDir.resolve("modules");
		this.settingsDir = configDir.resolve("settings");
		this.stateFile = configDir.resolve("state.properties");
		this.apiLoader = apiLoader;
		bus.setFaultHandler(this::onFault);
		readState();
	}

	public Path modulesDir() {
		return modulesDir;
	}

	public Collection<LoadedModule> modules() {
		return List.copyOf(modules.values());
	}

	public LoadedModule get(String id) {
		return modules.get(id);
	}

	public String serverTag() {
		return serverTag;
	}

	public int pendingUnloads() {
		return pending.size();
	}

	// ---------------------------------------------------------------- scheduling

	/** Queue an operation for the next safe point. Safe to call from any thread. */
	public void request(Runnable op) {
		queue.add(op);
	}

	/** Called by the game at the end of every client tick. */
	public void safePoint() {
		for (Runnable op; (op = queue.poll()) != null; ) op.run();
		checkUnloads(false);
	}

	// ---------------------------------------------------------------- registration and loading

	public void registerBuiltin(ModuleManifest manifest, Supplier<SwitchboardModule> factory) {
		if (modules.containsKey(manifest.id())) throw new IllegalArgumentException("duplicate module " + manifest.id());
		modules.put(manifest.id(), new LoadedModule(manifest, LoadedModule.Source.BUILTIN, null, null, "built-in", factory, null));
	}

	/** Loads every jar in modules/ that isn't loaded yet. */
	public List<Result> rescan() {
		List<Result> out = new ArrayList<>();
		if (!Files.isDirectory(modulesDir)) return out;
		List<Path> jars;
		try (Stream<Path> s = Files.list(modulesDir)) {
			jars = s.filter(p -> p.getFileName().toString().endsWith(".jar")).sorted().toList();
		} catch (IOException e) {
			out.add(Result.fail("could not list " + modulesDir + ": " + e.getMessage()));
			return out;
		}
		for (Path jar : jars) {
			boolean known = modules.values().stream().anyMatch(m -> jar.equals(m.jar()));
			if (!known) out.add(loadJar(jar));
		}
		return out;
	}

	/** Loads a jar that sits in modules/. Names outside that folder are refused. */
	public Result loadFile(String fileName) {
		Path jar = modulesDir.resolve(fileName).normalize();
		if (!jar.getParent().equals(modulesDir.normalize()) || !fileName.endsWith(".jar")) {
			return refuse("load", fileName, "only .jar files directly inside " + modulesDir + " can be loaded");
		}
		if (!Files.isRegularFile(jar)) return refuse("load", fileName, "no such file in modules/");
		return loadJar(jar);
	}

	public Result loadJar(Path path) {
		String file = path.getFileName().toString();
		ModuleJar jar;
		try {
			jar = ModuleJar.read(path);
		} catch (IOException e) {
			return refuse("load", file, "unreadable jar: " + e.getMessage());
		}
		audit.append("load-attempt", file + " sha256=" + jar.sha256());

		byte[] sig;
		Path sigFile = path.resolveSibling(file + ".sig");
		try {
			sig = Files.readAllBytes(sigFile);
		} catch (IOException e) {
			return refuse("load", file, "not signed (no " + sigFile.getFileName() + ")");
		}
		String signer = trust.signer(jar.bytes(), sig).orElse(null);
		if (signer == null) return refuse("load", file, "signature doesn't match any trusted key (" + trust.keyCount() + " trusted)");
		if (!trust.allowlisted(jar.sha256())) return refuse("load", file, "signed by " + signer + " but this build's hash isn't in allowlist.txt");

		ModuleManifest manifest;
		try {
			manifest = ModuleManifest.parse(jar.manifestText());
		} catch (IOException | IllegalArgumentException e) {
			return refuse("load", file, "bad manifest: " + e.getMessage());
		}
		if (modules.containsKey(manifest.id())) return refuse("load", file, "a module with id " + manifest.id() + " is already loaded");

		List<String> violations = BytecodeScanner.scan(jar.classes());
		if (!violations.isEmpty()) {
			String first = String.join("; ", violations.subList(0, Math.min(5, violations.size())));
			return refuse("load", file, violations.size() + " code policy violation(s): " + first);
		}
		if (!jar.classes().containsKey(manifest.main())) return refuse("load", file, "main class " + manifest.main() + " is not in the jar");

		ModuleClassLoader loader = new ModuleClassLoader(manifest.id(), jar.classes(), apiLoader);
		Constructor<?> ctor;
		try {
			// Not initialised here: no module code runs until it is enabled.
			Class<?> main = Class.forName(manifest.main(), false, loader);
			if (!SwitchboardModule.class.isAssignableFrom(main)) return refuse("load", file, manifest.main() + " does not implement SwitchboardModule");
			if (!Modifier.isPublic(main.getModifiers())) return refuse("load", file, manifest.main() + " is not public");
			ctor = main.getConstructor();
		} catch (ReflectiveOperationException | LinkageError e) {
			return refuse("load", file, "main class failed to load: " + e);
		}
		Supplier<SwitchboardModule> factory = () -> {
			try {
				return (SwitchboardModule) ctor.newInstance();
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e.getCause() != null ? e.getCause() : e);
			}
		};
		modules.put(manifest.id(), new LoadedModule(manifest, LoadedModule.Source.JAR, path, jar.sha256(), signer, factory, loader));
		audit.append("loaded", manifest.id() + " " + manifest.version() + " from " + file + " signer=" + signer + " sha256=" + jar.sha256());
		return Result.ok("loaded " + manifest.name() + " " + manifest.version() + " (signed by " + signer + ")");
	}

	// ---------------------------------------------------------------- enable / disable

	public Result enable(String id) {
		LoadedModule m = modules.get(id);
		if (m == null) return Result.fail("no module " + id);
		if (m.enabled()) return Result.ok(id + " is already on");
		if (!m.manifest().allowedOn(serverTag)) {
			return refuse("enable", id, "not allowed on " + serverTag + " (its manifest doesn't list allowedOn=" + serverTag + ")");
		}
		Result r = enableInternal(m, "user");
		if (r.ok()) {
			m.faulted = false;
			m.policySuspended = false;
			wanted.add(id);
			saveState();
		}
		return r;
	}

	public Result disable(String id) {
		LoadedModule m = modules.get(id);
		if (m == null) return Result.fail("no module " + id);
		m.policySuspended = false;
		wanted.remove(id);
		saveState();
		if (!m.enabled()) return Result.ok(id + " is already off");
		disableInternal(m, "user");
		return Result.ok("disabled " + id);
	}

	private Result enableInternal(LoadedModule m, String reason) {
		ContextImpl ctx = new ContextImpl(m.id(), bus, host, settings.computeIfAbsent(m.id(),
				k -> new PropertiesSettings(settingsDir.resolve(k + ".properties"))));
		SwitchboardModule instance;
		try {
			instance = m.factory.get();
			instance.enable(ctx);
		} catch (Throwable t) {
			if (t instanceof VirtualMachineError vme) throw vme;
			ctx.close();
			bus.removeOwner(m.id());
			host.log("module " + m.id() + " failed to enable: " + t);
			return refuse("enable", m.id(), "failed to start: " + t);
		}
		m.instance = instance;
		m.context = ctx;
		audit.append("enabled", m.id() + " (" + reason + ")");
		return Result.ok("enabled " + m.manifest().name());
	}

	private void disableInternal(LoadedModule m, String reason) {
		SwitchboardModule instance = m.instance;
		if (instance == null) return;
		try {
			instance.disable();
		} catch (Throwable t) {
			if (t instanceof VirtualMachineError vme) throw vme;
			host.log("module " + m.id() + " threw in disable (hooks removed anyway): " + t);
		}
		m.context.close();
		bus.removeOwner(m.id());
		m.instance = null;
		m.context = null;
		audit.append("disabled", m.id() + " (" + reason + ")");
	}

	// ---------------------------------------------------------------- unload / reload

	public Result unload(String id) {
		LoadedModule m = modules.get(id);
		if (m == null) return Result.fail("no module " + id);
		if (m.source() == LoadedModule.Source.BUILTIN) return Result.fail(id + " is built in; it can be disabled but not unloaded");
		disableInternal(m, "unload");
		modules.remove(id);
		settings.remove(id);
		pending.add(new PendingUnload(id, m.loader));
		m.loader = null;
		m.factory = null;
		audit.append("unloaded", id + " (waiting for the classloader to be collected)");
		return Result.ok("unloaded " + id);
	}

	/** Unload, read the jar again from disk (full verification), and turn it back on if it was on. */
	public Result reload(String id) {
		LoadedModule m = modules.get(id);
		if (m == null) return Result.fail("no module " + id);
		if (m.source() == LoadedModule.Source.BUILTIN) return Result.fail(id + " is built in and can't be reloaded");
		boolean on = wanted.contains(id);
		Path jar = m.jar();
		unload(id);
		Result loaded = loadJar(jar);
		if (!loaded.ok()) return loaded;
		if (on) {
			Result en = enable(id);
			return new Result(en.ok(), loaded.message() + "; " + en.message());
		}
		return loaded;
	}

	/**
	 * Checks unloaded modules' classloaders. Normally driven by {@link #safePoint}; {@code force}
	 * runs a GC now and reports immediately (used by tests and {@code /sb gc}).
	 *
	 * @return ids whose loader is still alive
	 */
	public List<String> checkUnloads(boolean force) {
		List<String> alive = new ArrayList<>();
		boolean gcDone = false;
		for (Iterator<PendingUnload> it = pending.iterator(); it.hasNext(); ) {
			PendingUnload p = it.next();
			p.age++;
			boolean due = force || p.age == LEAK_FIRST_CHECK || p.age % 100 == 0;
			if (!due) {
				alive.add(p.id);
				continue;
			}
			if (!gcDone) {
				System.gc();
				gcDone = true;
			}
			if (p.loader.get() == null) {
				it.remove();
				audit.append("unload-clean", p.id + " classloader collected");
				host.notify(p.id + " unloaded cleanly");
			} else if (p.age >= LEAK_GIVE_UP) {
				it.remove();
				audit.append("unload-leak", p.id + " classloader still reachable after " + p.age + " ticks");
				host.notify(p.id + " left something behind (its classes are still in memory); restart to free it");
			} else {
				alive.add(p.id);
			}
		}
		return alive;
	}

	// ---------------------------------------------------------------- server policy and faults

	/** Call on join and on disconnect (with ""). Applies immediately: this must not wait a tick. */
	public void onServerChanged(String address) {
		String tag = ServerPolicy.tagFor(address);
		if (Objects.equals(tag, serverTag)) return;
		serverTag = tag;
		audit.append("policy", tag == null ? "no server policy" : "server policy " + tag);
		List<String> off = new ArrayList<>(), back = new ArrayList<>();
		for (LoadedModule m : modules.values()) {
			if (m.enabled() && !m.manifest().allowedOn(tag)) {
				disableInternal(m, "policy " + tag);
				m.policySuspended = true;
				off.add(m.id());
			}
		}
		for (LoadedModule m : modules.values()) {
			if (m.policySuspended && m.manifest().allowedOn(tag) && wanted.contains(m.id())) {
				if (enableInternal(m, "policy lifted").ok()) back.add(m.id());
				m.policySuspended = false;
			}
		}
		if (!off.isEmpty()) host.notify("off on " + tag + ": " + String.join(", ", off));
		if (!back.isEmpty()) host.notify("back on: " + String.join(", ", back));
	}

	/** Enables whatever was on last session (call once after loading, before joining a server). */
	public void restoreState() {
		for (String id : List.copyOf(wanted)) {
			LoadedModule m = modules.get(id);
			if (m != null && !m.enabled() && m.manifest().allowedOn(serverTag)) enableInternal(m, "restored");
		}
	}

	private void onFault(String owner, Throwable t) {
		host.log("module " + owner + " threw: " + t);
		request(() -> {
			LoadedModule m = modules.get(owner);
			if (m == null || !m.enabled() || m.faulted) return;
			m.faulted = true;
			disableInternal(m, "crashed: " + t);
			wanted.remove(owner);
			saveState();
			host.notify(owner + " crashed and was turned off: " + t);
		});
	}

	private Result refuse(String action, String what, String why) {
		audit.append("refused-" + action, what + ": " + why);
		return Result.fail(what + ": " + why);
	}

	// ---------------------------------------------------------------- state

	private void readState() {
		if (!Files.isRegularFile(stateFile)) return;
		Properties p = new Properties();
		try (Reader r = Files.newBufferedReader(stateFile, StandardCharsets.UTF_8)) {
			p.load(r);
		} catch (IOException e) {
			return;
		}
		wanted.addAll(ModuleManifest.tags(p.getProperty("enabled", "")));
	}

	private void saveState() {
		Properties p = new Properties();
		p.setProperty("enabled", String.join(",", wanted));
		try {
			Files.createDirectories(stateFile.getParent());
			try (Writer w = Files.newBufferedWriter(stateFile, StandardCharsets.UTF_8)) {
				p.store(w, "modules switched on by the player");
			}
		} catch (IOException e) {
			host.log("could not save " + stateFile + ": " + e);
		}
	}
}
