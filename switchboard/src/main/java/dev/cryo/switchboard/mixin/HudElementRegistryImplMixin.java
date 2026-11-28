package dev.cryo.switchboard.mixin;

import dev.cryo.switchboard.realmods.HudLedger;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.fabricmc.fabric.impl.client.rendering.hud.HudElementRegistryImpl;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Each add or replace from a mutable mod is cancelled and made again with the element wrapped in a
 * mute gate. The second call sees a gate and goes through untouched. Elements from protected mods
 * (Fabric API, Switchboard, the game) are left alone. Checked against fabric-rendering-v1 25.3.3.
 */
@Mixin(value = HudElementRegistryImpl.class, remap = false)
public abstract class HudElementRegistryImplMixin {
	@Inject(method = "addFirst", at = @At("HEAD"), cancellable = true, require = 1)
	private static void switchboard$addFirst(Identifier id, HudElement element, CallbackInfo ci) {
		if (HudLedger.isGate(element)) return;
		HudElement gated = HudLedger.gate(id, element);
		if (gated == element) return;
		ci.cancel();
		HudElementRegistryImpl.addFirst(id, gated);
	}

	@Inject(method = "addLast", at = @At("HEAD"), cancellable = true, require = 1)
	private static void switchboard$addLast(Identifier id, HudElement element, CallbackInfo ci) {
		if (HudLedger.isGate(element)) return;
		HudElement gated = HudLedger.gate(id, element);
		if (gated == element) return;
		ci.cancel();
		HudElementRegistryImpl.addLast(id, gated);
	}

	@Inject(method = "attachElementBefore", at = @At("HEAD"), cancellable = true, require = 1)
	private static void switchboard$attachBefore(Identifier before, Identifier id, HudElement element, CallbackInfo ci) {
		if (HudLedger.isGate(element)) return;
		HudElement gated = HudLedger.gate(id, element);
		if (gated == element) return;
		ci.cancel();
		HudElementRegistryImpl.attachElementBefore(before, id, gated);
	}

	@Inject(method = "attachElementAfter", at = @At("HEAD"), cancellable = true, require = 1)
	private static void switchboard$attachAfter(Identifier after, Identifier id, HudElement element, CallbackInfo ci) {
		if (HudLedger.isGate(element)) return;
		HudElement gated = HudLedger.gate(id, element);
		if (gated == element) return;
		ci.cancel();
		HudElementRegistryImpl.attachElementAfter(after, id, gated);
	}

	@Inject(method = "replaceElement", at = @At("HEAD"), cancellable = true, require = 1)
	private static void switchboard$replace(Identifier id, Function<HudElement, HudElement> replacer, CallbackInfo ci) {
		if (HudLedger.isGate(replacer)) return;
		Function<HudElement, HudElement> gated = HudLedger.gateReplace(id, replacer);
		if (gated == replacer) return;
		ci.cancel();
		HudElementRegistryImpl.replaceElement(id, gated);
	}

	@Inject(method = "removeElement", at = @At("HEAD"), require = 1)
	private static void switchboard$remove(Identifier id, CallbackInfo ci) {
		HudLedger.removed(id);
	}
}
