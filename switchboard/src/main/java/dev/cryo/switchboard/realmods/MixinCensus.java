package dev.cryo.switchboard.realmods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Counts the mixins a mod declares, so Switchboard can say what muting leaves running. Mixins are
 * applied when a class loads and can't be taken back out, so a muted mod with mixins is only partly
 * off.
 *
 * <p>The count comes from the mod's own mixin configs (the "mixins" list in fabric.mod.json, then
 * each config's common and client lists), including any mods nested in its jar. A mixin plugin can
 * skip some of them at load time, so this is what the mod asked for, not a live reading from Mixin.
 */
public final class MixinCensus {
	public record Report(int mixins, Set<String> targets, List<String> configs) {
		public static final Report NONE = new Report(0, Set.of(), List.of());
	}

	private static final Map<String, Report> CACHE = new ConcurrentHashMap<>();

	private MixinCensus() {}

	public static Report of(String modId) {
		return CACHE.computeIfAbsent(modId, MixinCensus::count);
	}

	private static Report count(String modId) {
		Optional<ModContainer> mod = FabricLoader.getInstance().getModContainer(modId);
		if (mod.isEmpty()) return Report.NONE;
		int mixins = 0;
		Set<String> targets = new TreeSet<>();
		List<String> configs = new ArrayList<>();
		for (ModContainer m : withNested(mod.get())) {
			if (!m.getMetadata().getId().equals(modId) && !Owners.mutable(m.getMetadata().getId())) continue;
			for (String config : configNames(m)) {
				JsonObject json = readJson(m, config);
				if (json == null) continue;
				configs.add(config);
				String pkg = json.has("package") ? json.get("package").getAsString() : "";
				for (String list : new String[] {"mixins", "client"}) {
					if (!(json.get(list) instanceof JsonArray arr)) continue;
					for (JsonElement e : arr) {
						mixins++;
						String cls = pkg.isEmpty() ? e.getAsString() : pkg + "." + e.getAsString();
						targets.addAll(targetsOf(m, cls));
					}
				}
			}
		}
		return new Report(mixins, targets, configs);
	}

	private static List<ModContainer> withNested(ModContainer top) {
		List<ModContainer> out = new ArrayList<>();
		out.add(top);
		for (int i = 0; i < out.size(); i++) out.addAll(out.get(i).getContainedMods());
		return out;
	}

	private static Set<String> configNames(ModContainer mod) {
		Set<String> out = new LinkedHashSet<>();
		JsonObject json = readJson(mod, "fabric.mod.json");
		if (json == null || !(json.get("mixins") instanceof JsonArray arr)) return out;
		for (JsonElement e : arr) {
			if (e.isJsonPrimitive()) {
				out.add(e.getAsString());
			} else if (e instanceof JsonObject o && o.has("config")) {
				String env = o.has("environment") ? o.get("environment").getAsString() : "*";
				if (!env.equals("server")) out.add(o.get("config").getAsString());
			}
		}
		return out;
	}

	private static JsonObject readJson(ModContainer mod, String file) {
		Optional<Path> p = mod.findPath(file);
		if (p.isEmpty()) return null;
		try {
			return JsonParser.parseString(Files.readString(p.get(), StandardCharsets.UTF_8)).getAsJsonObject();
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** Reads the {@code @Mixin} annotation straight from the class file, without loading the class. */
	private static Set<String> targetsOf(ModContainer mod, String mixinClass) {
		Set<String> out = new LinkedHashSet<>();
		Optional<Path> p = mod.findPath(mixinClass.replace('.', '/') + ".class");
		if (p.isEmpty()) return out;
		try (InputStream in = Files.newInputStream(p.get())) {
			new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
				@Override
				public AnnotationVisitor visitAnnotation(String desc, boolean visible) {
					if (!desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")) return null;
					return new AnnotationVisitor(Opcodes.ASM9) {
						@Override
						public AnnotationVisitor visitArray(String name) {
							return new AnnotationVisitor(Opcodes.ASM9) {
								@Override
								public void visit(String n, Object value) {
									if (value instanceof Type t) out.add(t.getClassName());
									else if (value instanceof String s) out.add(s.replace('/', '.'));
								}
							};
						}
					};
				}
			}, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
		} catch (IOException | RuntimeException e) {
			// unreadable class: it still counts as a mixin, just without a known target
		}
		return out;
	}
}
