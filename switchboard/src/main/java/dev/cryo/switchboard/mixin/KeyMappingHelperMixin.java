package dev.cryo.switchboard.mixin;

import dev.cryo.switchboard.realmods.KeyLedger;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Records who registered each mod key. Checked against fabric-key-mapping-api-v1 2.0.5. */
@Mixin(value = KeyMappingHelper.class, remap = false)
public abstract class KeyMappingHelperMixin {
	@Inject(method = "registerKeyMapping", at = @At("RETURN"), require = 1)
	private static void switchboard$record(KeyMapping key, CallbackInfoReturnable<KeyMapping> cir) {
		KeyLedger.registered(cir.getReturnValue());
	}
}
