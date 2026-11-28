package dev.cryo.switchboard.mixin;

import dev.cryo.switchboard.realmods.KeyLedger;
import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A muted mod's keys read as not pressed. Presses made while muted are thrown away rather than
 * saved up, so unmuting doesn't fire a burst of old clicks.
 */
@Mixin(KeyMapping.class)
public abstract class KeyMappingMixin {
	@Shadow private int clickCount;

	@Inject(method = "consumeClick", at = @At("HEAD"), cancellable = true, require = 1)
	private void switchboard$muteClick(CallbackInfoReturnable<Boolean> cir) {
		if (KeyLedger.blocked((KeyMapping) (Object) this)) {
			clickCount = 0;
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "isDown", at = @At("HEAD"), cancellable = true, require = 1)
	private void switchboard$muteDown(CallbackInfoReturnable<Boolean> cir) {
		if (KeyLedger.blocked((KeyMapping) (Object) this)) cir.setReturnValue(false);
	}
}
