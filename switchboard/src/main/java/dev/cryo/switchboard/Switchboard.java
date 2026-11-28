package dev.cryo.switchboard;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import dev.cryo.switchboard.audit.AuditLog;
import dev.cryo.switchboard.builtin.ClockModule;
import dev.cryo.switchboard.builtin.PolicyDemoModule;
import dev.cryo.switchboard.builtin.WatchdogFilterModule;
import dev.cryo.switchboard.core.HookBus;
import dev.cryo.switchboard.core.LoadedModule;
import dev.cryo.switchboard.core.ModuleManager;
import dev.cryo.switchboard.core.Result;
import dev.cryo.switchboard.realmods.EventLedger;
import dev.cryo.switchboard.realmods.RealMods;
import dev.cryo.switchboard.realmods.SelfTest;
import dev.cryo.switchboard.security.TrustStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

/**
 * Switchboard core. Everything that touches the game is set up here, once, at startup: one HUD
 * element, one chat callback, one tooltip callback, one tick callback, four key slots and one
 * command. Modules never register anything with the game themselves; they attach to the
 * {@link HookBus}, which can let go of them again. That is the whole trick: the hooks are fixed,
 * what sits behind them is not.
 */
public final class Switchboard implements ClientModInitializer {
	private static ModuleManager manager;
	private static HookBus bus;
	private static AuditLog audit;
	private static RealMods realMods;
	private static final KeyMapping[] KEYS = new KeyMapping[HookBus.KEY_SLOTS];

	@Override
	public void onInitializeClient() {
		Path dir = FabricLoader.getInstance().getConfigDir().resolve("switchboard");
		McHost host = new McHost();
		TrustStore trust;
		try {
			Files.createDirectories(dir.resolve("modules"));
			trust = TrustStore.load(dir);
		} catch (IOException e) {
			host.log("could not read trust files, no external modules will load: " + e);
			trust = new TrustStore(java.util.Map.of(), java.util.Set.of());
		}
		bus = new HookBus();
		audit = new AuditLog(dir.resolve("audit.log"));
		manager = new ModuleManager(host, bus, audit, trust, dir, Switchboard.class.getClassLoader());
		audit.append("startup", "trusted keys=" + trust.keyCount() + " allowlist=" + (trust.allowlistActive() ? "on" : "off"));

		manager.registerBuiltin(ClockModule.MANIFEST, ClockModule::new);
		manager.registerBuiltin(WatchdogFilterModule.MANIFEST, WatchdogFilterModule::new);
		manager.registerBuiltin(PolicyDemoModule.MANIFEST, PolicyDemoModule::new);
		for (Result r : manager.rescan()) host.log(r.message());
		manager.restoreState();
		realMods = new RealMods(host, audit, dir, () -> Minecraft.getInstance().level != null);
		manager.onPolicyChange(realMods::onPolicyChange);

		registerHooks();
		registerKeys();
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, ctx) -> {
			var root = dispatcher.register(command("switchboard"));
			dispatcher.register(ClientCommands.literal("sb").redirect(root).executes(c -> list()));
		});
	}

	private static void registerHooks() {
		Minecraft mc = Minecraft.getInstance();
		HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT, Identifier.fromNamespaceAndPath("switchboard", "modules"), (g, delta) -> {
			if (bus.hud.isEmpty() || mc.gui.hud.isHidden()) return;
			bus.fireHud(new McCanvas(g, mc.font));
		});
		ClientReceiveMessageEvents.ALLOW_GAME.register((message, overlay) -> overlay || bus.chat.isEmpty() || bus.fireChat(message.getString()));
		ItemTooltipCallback.EVENT.register((stack, context, flag, lines) -> {
			if (bus.tooltip.isEmpty()) return;
			List<String> plain = lines.stream().map(Component::getString).toList();
			List<String> add = new ArrayList<>();
			bus.fireTooltip(stack.getHoverName().getString(), plain, add);
			for (String s : add) lines.add(Component.literal(s));
		});
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			manager.safePoint();
			bus.fireTick();
			for (int i = 0; i < KEYS.length; i++) {
				while (KEYS[i].consumeClick()) bus.fireKey(i + 1);
			}
		});
		// Saved mutes go on once every mod has finished starting up and registered its listeners.
		ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
			realMods.start();
			if (SelfTest.requested()) manager.request(() -> {
				Path out = FabricLoader.getInstance().getGameDir().resolve("switchboard-selftest.txt");
				boolean ok = SelfTest.run(realMods, out);
				McHost.LOG.info("self-test {}, see {}", ok ? "passed" : "FAILED", out);
				client.stop();
			});
		});
		// Policy is applied on join itself, not queued, so a disallowed module never runs a tick on the
		// server. The early phase runs it before other mods' join listeners, so a mod that gets muted
		// here doesn't see this join either.
		Identifier early = Identifier.fromNamespaceAndPath("switchboard", "policy");
		ClientPlayConnectionEvents.JOIN.addPhaseOrdering(early, Event.DEFAULT_PHASE);
		ClientPlayConnectionEvents.JOIN.register(early, (handler, sender, client) -> manager.onServerChanged(McHost.address()));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> manager.onServerChanged(""));
	}

	private static void registerKeys() {
		KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("switchboard", "modules"));
		for (int i = 0; i < KEYS.length; i++) {
			KEYS[i] = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.switchboard.slot" + (i + 1), InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, cat));
		}
	}

	// ---------------------------------------------------------------- commands

	private static final SuggestionProvider<FabricClientCommandSource> IDS = (c, b) ->
			SharedSuggestionProvider.suggest(manager.modules().stream().map(LoadedModule::id), b);

	private static final SuggestionProvider<FabricClientCommandSource> JARS = (c, b) -> {
		try (Stream<Path> s = Files.list(manager.modulesDir())) {
			return SharedSuggestionProvider.suggest(s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".jar")).toList(), b);
		} catch (IOException e) {
			return b.buildFuture();
		}
	};

	private static LiteralArgumentBuilder<FabricClientCommandSource> command(String name) {
		return ClientCommands.literal(name)
				.executes(c -> list())
				.then(ClientCommands.literal("list").executes(c -> list()))
				.then(idCommand("enable", manager::enable))
				.then(idCommand("disable", manager::disable))
				.then(idCommand("unload", manager::unload))
				.then(idCommand("reload", manager::reload))
				.then(ClientCommands.literal("load").then(ClientCommands.argument("file", StringArgumentType.greedyString()).suggests(JARS)
						.executes(c -> queue(() -> manager.loadFile(StringArgumentType.getString(c, "file"))))))
				.then(ClientCommands.literal("rescan").executes(c -> {
					manager.request(() -> {
						List<Result> rs = manager.rescan();
						if (rs.isEmpty()) McHost.say("§7no new jars in modules/");
						rs.forEach(Switchboard::report);
					});
					return 1;
				}))
				.then(ClientCommands.literal("gc").executes(c -> {
					manager.request(() -> {
						List<String> alive = manager.checkUnloads(true);
						McHost.say(alive.isEmpty() ? "§7no unloads waiting" : "§7still in memory: " + String.join(", ", alive));
					});
					return 1;
				}))
				.then(ClientCommands.literal("mods").executes(c -> mods()))
				.then(realModCommand("mute", MUTABLE, id -> realMods.mute(id)))
				.then(realModCommand("unmute", MUTED, id -> realMods.unmute(id)))
				.then(ClientCommands.literal("inspect").then(ClientCommands.argument("modid", StringArgumentType.word()).suggests(MUTABLE)
						.executes(c -> {
							String id = StringArgumentType.getString(c, "modid");
							if (!FabricLoader.getInstance().isModLoaded(id)) {
								McHost.say("§cno installed mod with id " + id);
								return 0;
							}
							for (String line : realMods.inspect(id)) McHost.say("§7" + line);
							return 1;
						})))
				.then(ClientCommands.literal("audit").executes(c -> {
					int bad = audit.verify();
					McHost.say(bad == -1 ? "§aaudit log chain intact" : "§caudit log chain broken at line " + bad);
					for (String line : audit.recent(8)) McHost.say("§8" + line.replace('\t', ' '));
					return 1;
				}));
	}

	private static LiteralArgumentBuilder<FabricClientCommandSource> idCommand(String name, Function<String, Result> op) {
		return ClientCommands.literal(name).then(ClientCommands.argument("id", StringArgumentType.word()).suggests(IDS)
				.executes(c -> queue(() -> op.apply(StringArgumentType.getString(c, "id")))));
	}

	private static final SuggestionProvider<FabricClientCommandSource> MUTABLE = (c, b) ->
			SharedSuggestionProvider.suggest(RealMods.mutableMods(), b);

	private static final SuggestionProvider<FabricClientCommandSource> MUTED = (c, b) ->
			SharedSuggestionProvider.suggest(RealMods.mutableMods().stream().filter(realMods::isMuted), b);

	private static LiteralArgumentBuilder<FabricClientCommandSource> realModCommand(String name, SuggestionProvider<FabricClientCommandSource> ids, Function<String, Result> op) {
		return ClientCommands.literal(name).then(ClientCommands.argument("modid", StringArgumentType.word()).suggests(ids)
				.executes(c -> queue(() -> op.apply(StringArgumentType.getString(c, "modid")))));
	}

	private static int mods() {
		McHost.say("§7installed mods (muting removes Fabric API hooks; mixins stay):");
		for (RealMods.Status s : realMods.statuses()) {
			String colour = !s.muted() ? "§a" : s.mixins().mixins() > 0 ? "§e" : "§6";
			McHost.say(" " + colour + s.id() + " §7" + s.describe());
		}
		McHost.say("§8" + EventLedger.events().size() + " events tracked. Fabric API, the game, the loader and Switchboard can't be muted.");
		return 1;
	}

	/** Commands never switch modules directly: the change happens at the end of the tick. */
	private static int queue(java.util.function.Supplier<Result> op) {
		manager.request(() -> report(op.get()));
		return 1;
	}

	private static void report(Result r) {
		McHost.say((r.ok() ? "§a" : "§c") + r.message());
	}

	private static int list() {
		String tag = manager.serverTag();
		McHost.say("§7modules" + (tag == null ? "" : " §8(server policy: §e" + tag + "§8)") + ":");
		for (LoadedModule m : manager.modules()) {
			String state = m.enabled() ? "§aon" : m.policySuspended() ? "§eoff (policy)" : m.faulted() ? "§coff (crashed)" : "§8off";
			String from = m.source() == LoadedModule.Source.BUILTIN ? "built-in" : m.jar().getFileName() + " by " + m.signer();
			String allowed = m.manifest().allowedOn().isEmpty() ? "" : " §8[" + String.join(",", m.manifest().allowedOn()) + "]";
			McHost.say(" " + state + " §f" + m.id() + " §7" + m.manifest().version() + " §8" + from + allowed);
		}
		if (manager.pendingUnloads() > 0) McHost.say("§8" + manager.pendingUnloads() + " unload(s) waiting for garbage collection");
		return 1;
	}
}
