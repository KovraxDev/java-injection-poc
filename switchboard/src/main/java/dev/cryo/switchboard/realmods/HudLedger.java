package dev.cryo.switchboard.realmods;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/**
 * HUD elements a mod adds through {@code HudElementRegistry} are wrapped in a gate when they're
 * registered. The gate checks {@link Mutes} every frame, so muting needs no change to the registry.
 * Replacements of another element (a mod restyling the vanilla hotbar, say) fall back to the
 * element they replaced while the mod is muted.
 *
 * <p>Removals can't be undone this way. They're counted so {@code /sb inspect} can say so.
 */
public final class HudLedger {
	public enum Kind { ADDED, REPLACED, REMOVED }

	public record Hook(Identifier id, String owner, Kind kind) {}

	/** Marks elements and functions that already went through here, so they aren't wrapped twice. */
	public interface Gate {}

	private static final List<Hook> HOOKS = new ArrayList<>();

	private HudLedger() {}

	public static boolean isGate(Object o) {
		return o instanceof Gate;
	}

	/** Wraps a new element. Elements from protected mods are returned as they are. */
	public static HudElement gate(Identifier id, HudElement element) {
		String owner = ownerOf(id, element);
		if (!Owners.mutable(owner)) return element;
		record(new Hook(id, owner, Kind.ADDED));
		return new Gated(owner, element);
	}

	/** Wraps a replacement so the original comes back while its owner is muted. */
	public static Function<HudElement, HudElement> gateReplace(Identifier id, Function<HudElement, HudElement> replacer) {
		String owner = ownerOf(id, replacer);
		if (!Owners.mutable(owner)) return replacer;
		record(new Hook(id, owner, Kind.REPLACED));
		return new GatedReplace(owner, replacer);
	}

	public static void removed(Identifier id) {
		String owner = Owners.caller();
		if (Owners.mutable(owner)) record(new Hook(id, owner, Kind.REMOVED));
	}

	public static synchronized List<Hook> hooks() {
		return List.copyOf(HOOKS);
	}

	public static Map<String, Integer> counts() {
		Map<String, Integer> out = new LinkedHashMap<>();
		for (Hook h : hooks()) if (h.kind() != Kind.REMOVED) out.merge(h.owner(), 1, Integer::sum);
		return out;
	}

	private static synchronized void record(Hook hook) {
		HOOKS.add(hook);
	}

	/** The element's own class first, then the caller, then the id's namespace if it's a mod id. */
	private static String ownerOf(Identifier id, Object code) {
		String owner = Owners.ofListener(code);
		if (!owner.equals(Owners.UNKNOWN)) return owner;
		return FabricLoader.getInstance().getModContainer(id.getNamespace())
				.map(m -> Owners.topLevel(m).getMetadata().getId())
				.orElse(Owners.UNKNOWN);
	}

	private record Gated(String owner, HudElement inner) implements HudElement, Gate {
		@Override
		public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker delta) {
			if (!Mutes.isMuted(owner)) inner.extractRenderState(graphics, delta);
		}
	}

	private record GatedReplace(String owner, Function<HudElement, HudElement> replacer) implements Function<HudElement, HudElement>, Gate {
		@Override
		public HudElement apply(HudElement original) {
			HudElement replacement = replacer.apply(original);
			return new Swap(owner, original, replacement);
		}
	}

	private record Swap(String owner, HudElement original, HudElement replacement) implements HudElement, Gate {
		@Override
		public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker delta) {
			(Mutes.isMuted(owner) ? original : replacement).extractRenderState(graphics, delta);
		}
	}
}
