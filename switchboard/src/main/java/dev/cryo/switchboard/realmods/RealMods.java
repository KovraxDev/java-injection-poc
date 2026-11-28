package dev.cryo.switchboard.realmods;

import dev.cryo.switchboard.audit.AuditLog;
import dev.cryo.switchboard.core.Host;
import dev.cryo.switchboard.core.ModuleManifest;
import dev.cryo.switchboard.core.Result;
import dev.cryo.switchboard.core.StateFile;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

/**
 * Mutes and unmutes real, installed Fabric mods.
 *
 * <p>A muted mod loses what it registered through Fabric API: event listeners, HUD elements and
 * key presses. Its mixins keep running, and so does anything it set up by itself (threads, its own
 * timers, direct access to the game). So a muted mod is "partly off", and this class never calls it
 * off. That matters most for server policy: on Hypixel a mod that's still loaded can still get you
 * punished, muted or not.
 *
 * <p>Two reasons a mod can be muted: the player asked (saved in state.properties as
 * {@code mutedMods}) or the server policy asked (real-mods.properties lists which mods are allowed
 * on which servers). Policy mutes are never saved and lift when you leave.
 */
public final class RealMods {
	public static final String POLICY_FILE = "real-mods.properties";

	public record Status(String id, String name, boolean muted, boolean byPolicy, int events, int hud, int keys, MixinCensus.Report mixins) {
		/** The one-line summary used by /sb mods. */
		public String describe() {
			String hooks = events + " events, " + hud + " HUD, " + keys + " keys";
			if (!muted) return "on: " + hooks + (mixins.mixins() > 0 ? "; " + mixins.mixins() + " mixins" : "");
			String why = byPolicy ? " (server policy)" : "";
			if (mixins.mixins() > 0) return "partly off" + why + ": " + hooks + " removed; " + mixins.mixins() + " mixins still active";
			return "muted" + why + ": " + hooks + " removed; no mixins declared, but its own code may still run";
		}
	}

	private final Host host;
	private final AuditLog audit;
	private final Path stateFile, policyFile;
	private final BooleanSupplier inWorld;
	private final Set<String> userMuted = new LinkedHashSet<>();
	private final Set<String> policyMuted = new LinkedHashSet<>();
	private boolean persist = true;

	public RealMods(Host host, AuditLog audit, Path configDir, BooleanSupplier inWorld) {
		this.host = host;
		this.audit = audit;
		this.stateFile = configDir.resolve("state.properties");
		this.policyFile = configDir.resolve(POLICY_FILE);
		this.inWorld = inWorld;
		userMuted.addAll(ModuleManifest.tags(StateFile.read(stateFile).getProperty("mutedMods", "")));
		writeDefaultPolicy();
	}

	/** The self-test mutes and unmutes everything; it mustn't overwrite the player's choices. */
	public void setPersist(boolean persist) {
		this.persist = persist;
	}

	/**
	 * Applies saved mutes. Called at CLIENT_STARTED: by then every mod's initialiser has run and
	 * registered its listeners, so there's something to take out. Anything a muted mod did during
	 * startup (including its initialiser) has already happened.
	 */
	public void start() {
		Set<String> unknown = new TreeSet<>();
		for (String id : userMuted) if (!installed(id)) unknown.add(id);
		apply(Set.copyOf(userMuted));
		if (!userMuted.isEmpty()) {
			audit.append("realmod-restore", "muted at startup: " + String.join(",", userMuted)
					+ (unknown.isEmpty() ? "" : " (not installed: " + String.join(",", unknown) + ")"));
		}
	}

	// ---------------------------------------------------------------- commands

	public Result mute(String id) {
		Result bad = check(id);
		if (bad != null) return bad;
		if (userMuted.contains(id)) return Result.ok(id + " is already muted");
		userMuted.add(id);
		save();
		apply(Set.of(id));
		Status s = status(id);
		audit.append("realmod-mute", id + " (user): " + s.describe());
		return Result.ok(id + " " + s.describe());
	}

	public Result unmute(String id) {
		Result bad = check(id);
		if (bad != null) return bad;
		if (policyMuted.contains(id)) {
			return Result.fail(id + " is muted by server policy here; it comes back when you leave (or list it in " + POLICY_FILE + ")");
		}
		if (!userMuted.remove(id)) return Result.ok(id + " isn't muted");
		save();
		apply(Set.of(id));
		audit.append("realmod-unmute", id + " (user)");
		String note = inWorld.getAsBoolean() ? ". It missed everything that happened while muted (joining, world load); rejoin if it misbehaves" : "";
		return Result.ok("unmuted " + id + note);
	}

	/** Called right after the module side has handled a policy change. */
	public void onPolicyChange(String tag) {
		Set<String> before = Set.copyOf(policyMuted);
		policyMuted.clear();
		if (tag != null) {
			Properties allowed = readPolicy();
			for (String id : mutableMods()) {
				if (!ModuleManifest.tags(allowed.getProperty(id, "")).contains(tag)) policyMuted.add(id);
			}
		}
		Set<String> changed = new HashSet<>(before);
		changed.addAll(policyMuted);
		changed.removeIf(id -> before.contains(id) == policyMuted.contains(id));
		if (changed.isEmpty()) return;
		apply(changed);

		Set<String> newly = new TreeSet<>(policyMuted);
		newly.removeAll(before);
		newly.removeAll(userMuted);
		if (!newly.isEmpty()) {
			int mixins = newly.stream().mapToInt(id -> MixinCensus.of(id).mixins()).sum();
			audit.append("realmod-policy", "muted on " + tag + ": " + String.join(",", newly) + " (" + mixins + " mixins still active)");
			host.notify("muted on " + tag + ": " + String.join(", ", newly) + ". Their hooks are removed but "
					+ mixins + " mixins are still active, so they are not off. Remove them from the mods folder if they aren't allowed here.");
		}
		Set<String> lifted = new TreeSet<>(before);
		lifted.removeAll(policyMuted);
		lifted.removeAll(userMuted);
		if (!lifted.isEmpty()) {
			audit.append("realmod-policy", "policy lifted: " + String.join(",", lifted));
			host.notify("unmuted (policy lifted): " + String.join(", ", lifted));
		}
	}

	// ---------------------------------------------------------------- reading

	public boolean isMuted(String id) {
		return Mutes.isMuted(id);
	}

	/** Installed top-level mods that Switchboard is allowed to mute, sorted by id. */
	public static List<String> mutableMods() {
		Set<String> out = new TreeSet<>();
		for (ModContainer m : FabricLoader.getInstance().getAllMods()) {
			String id = m.getMetadata().getId();
			if (m.getContainingMod().isEmpty() && Owners.mutable(id)) out.add(id);
		}
		return new ArrayList<>(out);
	}

	public Status status(String id) {
		String name = FabricLoader.getInstance().getModContainer(id).map(m -> m.getMetadata().getName()).orElse(id);
		Map<String, Integer> ev = EventLedger.counts(), hud = HudLedger.counts(), keys = KeyLedger.counts();
		return new Status(id, name, Mutes.isMuted(id), policyMuted.contains(id) && !userMuted.contains(id),
				ev.getOrDefault(id, 0), hud.getOrDefault(id, 0), keys.getOrDefault(id, 0), MixinCensus.of(id));
	}

	public List<Status> statuses() {
		return mutableMods().stream().map(this::status).toList();
	}

	/** Every hook Switchboard caught for this mod, by kind, for /sb inspect. */
	public List<String> inspect(String id) {
		List<String> out = new ArrayList<>();
		out.add(status(id).describe());
		for (String e : EventLedger.describe(id)) out.add("event " + e);
		for (HudLedger.Hook h : HudLedger.hooks()) {
			if (!h.owner().equals(id)) continue;
			out.add(switch (h.kind()) {
				case ADDED -> "hud " + h.id();
				case REPLACED -> "hud replaces " + h.id() + " (the original shows while muted)";
				case REMOVED -> "hud removed " + h.id() + " (can't be undone by muting)";
			});
		}
		for (String k : KeyLedger.describe(id)) out.add("key " + k);
		MixinCensus.Report m = MixinCensus.of(id);
		if (m.mixins() > 0) {
			out.add("mixins: " + m.mixins() + " from " + String.join(", ", m.configs()) + ", changing " + m.targets().size() + " classes:");
			for (String t : m.targets()) out.add("  " + t);
		}
		out.add("not covered yet: client commands, packet receivers, anything it set up without Fabric API");
		return out;
	}

	// ---------------------------------------------------------------- internals

	private Result check(String id) {
		if (!installed(id)) return Result.fail("no installed mod with id " + id);
		if (!Owners.mutable(id)) return Result.fail(id + " can't be muted (Switchboard never mutes the game, the loader, Fabric API or itself)");
		if (FabricLoader.getInstance().getModContainer(id).flatMap(ModContainer::getContainingMod).isPresent()) {
			return Result.fail(id + " is bundled inside another mod; mute that mod instead");
		}
		return null;
	}

	/** Recomputes the muted set and rebuilds the events of the mods whose state changed. */
	private void apply(Set<String> changed) {
		Set<String> all = new LinkedHashSet<>(userMuted);
		all.addAll(policyMuted);
		Mutes.set(all);
		EventLedger.refresh(changed);
	}

	private static boolean installed(String id) {
		return FabricLoader.getInstance().isModLoaded(id);
	}

	private void save() {
		if (!persist) return;
		try {
			StateFile.put(stateFile, "mutedMods", String.join(",", userMuted));
		} catch (IOException e) {
			host.log("could not save " + stateFile + ": " + e);
		}
	}

	private Properties readPolicy() {
		Properties p = new Properties();
		try (Reader r = Files.newBufferedReader(policyFile, StandardCharsets.UTF_8)) {
			p.load(r);
		} catch (IOException e) {
			// no file: nothing is allowed on tagged servers
		}
		return p;
	}

	private void writeDefaultPolicy() {
		if (Files.exists(policyFile)) return;
		String text = """
				# Which real mods may stay unmuted on servers that have a policy (right now: hypixel).
				# One line per mod id, with the servers it's allowed on, for example:
				#
				#   kovtils=hypixel
				#   skyblocker=hypixel
				#
				# On such a server, any mod not listed here is muted when you join. Muting removes its
				# event listeners, HUD elements and keys, but its mixins keep running, so a muted mod is
				# NOT the same as an uninstalled one. Listing a mod here is your call, not a promise
				# that the server allows it.
				""";
		try {
			Files.createDirectories(policyFile.getParent());
			Files.writeString(policyFile, text, StandardCharsets.UTF_8);
		} catch (IOException e) {
			host.log("could not write " + policyFile + ": " + e);
		}
	}
}
