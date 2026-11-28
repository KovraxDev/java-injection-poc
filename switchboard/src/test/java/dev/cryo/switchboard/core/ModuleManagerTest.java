package dev.cryo.switchboard.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.cryo.switchboard.api.HudCanvas;
import dev.cryo.switchboard.api.SwitchboardModule;
import dev.cryo.switchboard.api.ModuleContext;
import dev.cryo.switchboard.audit.AuditLog;
import dev.cryo.switchboard.security.Crypto;
import dev.cryo.switchboard.security.TrustStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModuleManagerTest {
	@TempDir
	Path dir;
	KeyPair keys;
	FakeHost host;
	HookBus bus;
	AuditLog audit;
	ModuleManager mgr;

	static final class FakeHost implements Host {
		final List<String> printed = new ArrayList<>(), notes = new ArrayList<>();
		String server = "";

		@Override
		public void print(String moduleId, String message) {
			printed.add(moduleId + ": " + message);
		}

		@Override
		public void notify(String message) {
			notes.add(message);
		}

		@Override
		public void log(String message) {}

		@Override
		public String server() {
			return server;
		}
	}

	static final class FakeCanvas implements HudCanvas {
		final List<String> drawn = new ArrayList<>();

		@Override
		public void text(String text, int x, int y, int argb) {
			drawn.add(text);
		}

		@Override
		public int textWidth(String text) {
			return text.length() * 6;
		}

		@Override
		public int width() {
			return 400;
		}

		@Override
		public int height() {
			return 300;
		}
	}

	@BeforeEach
	void setUp() throws Exception {
		keys = TestJars.keys();
		mgr = manager(new TrustStore(Map.of("test", keys.getPublic()), Set.of()));
	}

	ModuleManager manager(TrustStore trust) throws Exception {
		Files.createDirectories(dir.resolve("modules"));
		host = new FakeHost();
		bus = new HookBus();
		audit = new AuditLog(dir.resolve("audit.log"));
		return new ModuleManager(host, bus, audit, trust, dir, ModuleManagerTest.class.getClassLoader());
	}

	Path goodJar(String id, String allowedOn) throws Exception {
		String pkg = "t." + id.replace('-', '_');
		Path jar = TestJars.jar(dir.resolve("modules"), id + ".jar", TestJars.manifest(id, pkg + ".Good", allowedOn),
				Map.of(pkg + ".Good", TestJars.goodSource(pkg)));
		TestJars.sign(keys.getPrivate(), jar);
		return jar;
	}

	Path jarWith(String id, String body) throws Exception {
		String src = "package t.bad; import dev.cryo.switchboard.api.*; public final class Bad implements SwitchboardModule {"
				+ " public void enable(ModuleContext c) { " + body + " } }";
		Path jar = TestJars.jar(dir.resolve("modules"), id + ".jar", TestJars.manifest(id, "t.bad.Bad", null), Map.of("t.bad.Bad", src));
		TestJars.sign(keys.getPrivate(), jar);
		return jar;
	}

	/** Forces GCs until nothing is waiting, or gives up. @return ids still in memory */
	List<String> awaitUnloads() throws InterruptedException {
		List<String> alive = List.of();
		for (int i = 0; i < 30; i++) {
			alive = mgr.checkUnloads(true);
			if (alive.isEmpty()) break;
			Thread.sleep(50);
		}
		return alive;
	}

	// ------------------------------------------------------------------ lifecycle

	@Test
	void loadEnableDisableUnloadLeavesNothingBehind() throws Exception {
		Path jar = goodJar("good", "hypixel");
		assertTrue(mgr.loadJar(jar).ok());
		assertTrue(mgr.enable("good").ok());
		assertEquals(5, bus.count("good"));

		FakeCanvas canvas = new FakeCanvas();
		bus.fireTick();
		bus.fireHud(canvas);
		assertEquals(List.of("hi good 1"), canvas.drawn);
		assertFalse(bus.fireChat("please hide me"));
		assertTrue(bus.fireChat("normal line"));
		List<String> add = new ArrayList<>();
		bus.fireTooltip("Hyperion", List.of(), add);
		assertEquals(List.of("tip for Hyperion"), add);
		bus.fireKey(1);
		assertEquals(List.of("good: key"), host.printed);

		assertTrue(mgr.disable("good").ok());
		assertEquals(0, bus.count("good"));
		assertTrue(bus.fireChat("please hide me"), "a disabled module must not filter chat");

		assertTrue(mgr.unload("good").ok());
		assertNull(mgr.get("good"));
		assertEquals(List.of(), awaitUnloads(), "the module's classloader should be garbage collected");
		assertTrue(host.notes.contains("good unloaded cleanly"));
	}

	@Test
	void theExampleModulePassesThePolicy() throws Exception {
		Path root = Path.of("example-module/src/main");
		Path jar = TestJars.jar(dir.resolve("modules"), "hello.jar",
				Files.readString(root.resolve("resources/" + ModuleManifest.FILE)),
				Map.of("dev.example.hello.HelloModule", Files.readString(root.resolve("java/dev/example/hello/HelloModule.java"))));
		TestJars.sign(keys.getPrivate(), jar);
		Result r = mgr.loadJar(jar);
		assertTrue(r.ok(), r.message());
		assertTrue(mgr.enable("hello").ok());
		assertEquals(List.of("hello: enabled"), host.printed);
	}

	@Test
	void hundredLoadUnloadCyclesDoNotLeak() throws Exception {
		Path jar = goodJar("cycle", null);
		for (int i = 0; i < 100; i++) {
			assertTrue(mgr.loadJar(jar).ok(), "cycle " + i);
			assertTrue(mgr.enable("cycle").ok());
			bus.fireTick();
			bus.fireHud(new FakeCanvas());
			assertTrue(mgr.unload("cycle").ok());
		}
		assertEquals(List.of(), awaitUnloads());
	}

	@Test
	void reloadPicksUpANewBuildAndKeepsItOn() throws Exception {
		Path jar = goodJar("re", null);
		assertTrue(mgr.loadJar(jar).ok());
		assertTrue(mgr.enable("re").ok());
		String before = mgr.get("re").sha256();

		String v2 = TestJars.goodSource("t.re").replace("\"hi \"", "\"v2 \"");
		TestJars.jar(dir.resolve("modules"), "re.jar", TestJars.manifest("re", "t.re.Good", null), Map.of("t.re.Good", v2));
		TestJars.sign(keys.getPrivate(), jar);

		Result r = mgr.reload("re");
		assertTrue(r.ok(), r.message());
		assertNotEquals(before, mgr.get("re").sha256());
		assertTrue(mgr.get("re").enabled());
		FakeCanvas canvas = new FakeCanvas();
		bus.fireHud(canvas);
		assertEquals(List.of("v2 re 0"), canvas.drawn);
		assertEquals(5, bus.count("re"), "old hooks must be gone, new ones registered once");
	}

	@Test
	void builtinsToggleButCannotBeUnloaded() {
		mgr.registerBuiltin(new ModuleManifest("b", "B", "1", "x", Set.of()), () -> ctx -> ctx.onTick(() -> {}));
		assertTrue(mgr.enable("b").ok());
		assertEquals(1, bus.count("b"));
		assertFalse(mgr.unload("b").ok());
		assertTrue(mgr.disable("b").ok());
		assertEquals(0, bus.count("b"));
	}

	@Test
	void enabledModulesAreRestoredNextSession() throws Exception {
		assertTrue(mgr.loadJar(goodJar("keep", null)).ok());
		assertTrue(mgr.enable("keep").ok());

		ModuleManager next = manager(new TrustStore(Map.of("test", keys.getPublic()), Set.of()));
		next.rescan();
		next.restoreState();
		assertTrue(next.get("keep").enabled());
	}

	// ------------------------------------------------------------------ trust

	@Test
	void unsignedJarIsRefused() throws Exception {
		Path jar = goodJar("nosig", null);
		Files.delete(jar.resolveSibling("nosig.jar.sig"));
		Result r = mgr.loadJar(jar);
		assertFalse(r.ok());
		assertTrue(r.message().contains("not signed"), r.message());
	}

	@Test
	void jarSignedByUnknownKeyIsRefused() throws Exception {
		Path jar = goodJar("stranger", null);
		TestJars.sign(TestJars.keys().getPrivate(), jar);
		Result r = mgr.loadJar(jar);
		assertFalse(r.ok());
		assertTrue(r.message().contains("doesn't match any trusted key"), r.message());
	}

	@Test
	void signatureFromAnotherBuildDoesNotCarryOver() throws Exception {
		Path a = goodJar("swap", null);
		String sigA = Files.readString(a.resolveSibling("swap.jar.sig"));
		// Same name, different contents, old signature: what a tampered download looks like.
		String evil = TestJars.goodSource("t.swap").replace("\"hi \"", "\"evil \"");
		TestJars.jar(dir.resolve("modules"), "swap.jar", TestJars.manifest("swap", "t.swap.Good", null), Map.of("t.swap.Good", evil));
		Files.writeString(a.resolveSibling("swap.jar.sig"), sigA);
		assertFalse(mgr.loadJar(a).ok());
	}

	@Test
	void allowlistPinsExactBuilds() throws Exception {
		Path jar = goodJar("pinned", null);
		String hash = Crypto.sha256(Files.readAllBytes(jar));

		mgr = manager(new TrustStore(Map.of("test", keys.getPublic()), Set.of("0".repeat(64))));
		Result r = mgr.loadJar(jar);
		assertFalse(r.ok());
		assertTrue(r.message().contains("allowlist"), r.message());

		mgr = manager(new TrustStore(Map.of("test", keys.getPublic()), Set.of(hash)));
		assertTrue(mgr.loadJar(jar).ok());
	}

	// ------------------------------------------------------------------ code policy

	@Test
	void processSpawningIsRefused() throws Exception {
		assertRefusedFor(jarWith("proc", "try { new ProcessBuilder(\"calc\").start(); } catch (Exception e) {}"), "java.lang.ProcessBuilder");
	}

	@Test
	void reflectionIsRefused() throws Exception {
		assertRefusedFor(jarWith("refl", "try { Class.forName(\"x.Y\"); } catch (Exception e) {}"), "java.lang.Class.forName");
	}

	@Test
	void systemIsRefused() throws Exception {
		assertRefusedFor(jarWith("sys", "System.exit(0);"), "java.lang.System");
	}

	@Test
	void reachingIntoTheGameIsRefused() throws Exception {
		assertRefusedFor(jarWith("mc", "Object o = net.minecraft.client.Minecraft.getInstance();"), "net.minecraft.client.Minecraft");
	}

	@Test
	void networkAndFilesAreRefused() throws Exception {
		assertRefusedFor(jarWith("net", "try { new java.net.Socket(\"example.com\", 80); } catch (Exception e) {}"), "java.net.Socket");
		assertRefusedFor(jarWith("files", "try { java.nio.file.Files.readString(java.nio.file.Path.of(\"x\")); } catch (Exception e) {}"), "java.nio.file.Files");
	}

	@Test
	void threadsAreRefused() throws Exception {
		assertRefusedFor(jarWith("thread", "new Thread(() -> {}).start();"), "java.lang.Thread");
	}

	@Test
	void classesInReservedPackagesAreRefused() throws Exception {
		String src = "package dev.cryo.switchboard.api; public final class Fake implements SwitchboardModule { public void enable(ModuleContext c) {} }";
		Path jar = TestJars.jar(dir.resolve("modules"), "spoof.jar", TestJars.manifest("spoof", "dev.cryo.switchboard.api.Fake", null),
				Map.of("dev.cryo.switchboard.api.Fake", src));
		TestJars.sign(keys.getPrivate(), jar);
		assertRefusedFor(jar, "reserved package");
	}

	void assertRefusedFor(Path jar, String expected) {
		Result r = mgr.loadJar(jar);
		assertFalse(r.ok(), "should have been refused: " + jar.getFileName());
		assertTrue(r.message().contains(expected), r.message());
	}

	// ------------------------------------------------------------------ server policy

	@Test
	void joiningHypixelTurnsOffUntaggedModulesAndLeavingRestoresThem() throws Exception {
		assertTrue(mgr.loadJar(goodJar("tagged", "hypixel")).ok());
		assertTrue(mgr.loadJar(goodJar("untagged", null)).ok());
		assertTrue(mgr.enable("tagged").ok());
		assertTrue(mgr.enable("untagged").ok());

		mgr.onServerChanged("MC.Hypixel.net:25565");
		assertEquals("hypixel", mgr.serverTag());
		assertTrue(mgr.get("tagged").enabled());
		assertFalse(mgr.get("untagged").enabled());
		assertTrue(mgr.get("untagged").policySuspended());
		assertEquals(0, bus.count("untagged"), "suspended means unhooked, not hidden");

		Result r = mgr.enable("untagged");
		assertFalse(r.ok());
		assertTrue(r.message().contains("not allowed on hypixel"), r.message());

		mgr.onServerChanged("");
		assertTrue(mgr.get("untagged").enabled());
		assertEquals(5, bus.count("untagged"));
	}

	@Test
	void disablingDuringPolicyKeepsItOffAfterLeaving() throws Exception {
		assertTrue(mgr.loadJar(goodJar("u", null)).ok());
		assertTrue(mgr.enable("u").ok());
		mgr.onServerChanged("hypixel.net");
		assertTrue(mgr.disable("u").ok());
		mgr.onServerChanged("localhost");
		assertFalse(mgr.get("u").enabled());
	}

	@Test
	void serverTags() {
		assertEquals("hypixel", ServerPolicy.tagFor("mc.hypixel.net"));
		assertEquals("hypixel", ServerPolicy.tagFor("hypixel.net"));
		assertEquals("hypixel", ServerPolicy.tagFor("alpha.hypixel.net:25565"));
		assertEquals("hypixel", ServerPolicy.tagFor("mc.hypixel.io."));
		assertNull(ServerPolicy.tagFor("nothypixel.net"));
		assertNull(ServerPolicy.tagFor("hypixel.net.evil.example"));
		assertNull(ServerPolicy.tagFor(""));
	}

	// ------------------------------------------------------------------ faults and contexts

	@Test
	void aCrashingModuleIsTurnedOffWithoutTakingOthersDown() throws Exception {
		mgr.registerBuiltin(new ModuleManifest("crashy", "C", "1", "x", Set.of()), () -> ctx -> ctx.onHud(c -> {
			throw new IllegalStateException("boom");
		}));
		mgr.registerBuiltin(new ModuleManifest("fine", "F", "1", "x", Set.of()), () -> ctx -> ctx.onHud(c -> c.text("ok", 0, 0, 0)));
		assertTrue(mgr.enable("crashy").ok());
		assertTrue(mgr.enable("fine").ok());

		FakeCanvas canvas = new FakeCanvas();
		bus.fireHud(canvas);
		assertEquals(List.of("ok"), canvas.drawn, "the frame still draws for other modules");
		mgr.safePoint();
		assertFalse(mgr.get("crashy").enabled());
		assertTrue(mgr.get("crashy").faulted());
		assertTrue(mgr.get("fine").enabled());
	}

	@Test
	void aModuleThatFailsToStartLeavesNoHooks() {
		mgr.registerBuiltin(new ModuleManifest("half", "H", "1", "x", Set.of()), () -> ctx -> {
			ctx.onTick(() -> {});
			throw new IllegalStateException("half started");
		});
		assertFalse(mgr.enable("half").ok());
		assertEquals(0, bus.count("half"));
	}

	@Test
	void aStaleContextCannotRegisterHooksAfterDisable() {
		ModuleContext[] kept = new ModuleContext[1];
		SwitchboardModule m = ctx -> kept[0] = ctx;
		mgr.registerBuiltin(new ModuleManifest("stale", "S", "1", "x", Set.of()), () -> m);
		assertTrue(mgr.enable("stale").ok());
		assertTrue(mgr.disable("stale").ok());
		assertThrows(IllegalStateException.class, () -> kept[0].onTick(() -> {}));
		assertEquals(0, bus.count("stale"));
	}

	@Test
	void requestsWaitForTheSafePoint() throws Exception {
		assertTrue(mgr.loadJar(goodJar("q", null)).ok());
		mgr.request(() -> mgr.enable("q"));
		assertFalse(mgr.get("q").enabled());
		mgr.safePoint();
		assertTrue(mgr.get("q").enabled());
	}

	@Test
	void loadFileStaysInsideTheModulesFolder() {
		Result r = mgr.loadFile("../audit.log");
		assertFalse(r.ok());
	}

	// ------------------------------------------------------------------ audit

	@Test
	void auditChainDetectsEdits() throws Exception {
		assertTrue(mgr.loadJar(goodJar("aud", null)).ok());
		assertTrue(mgr.enable("aud").ok());
		assertEquals(-1, audit.verify());

		Path log = dir.resolve("audit.log");
		List<String> lines = new ArrayList<>(Files.readAllLines(log));
		lines.set(1, lines.get(1).replace("aud", "xyz"));
		Files.write(log, lines);
		assertEquals(2, audit.verify());
	}
}
