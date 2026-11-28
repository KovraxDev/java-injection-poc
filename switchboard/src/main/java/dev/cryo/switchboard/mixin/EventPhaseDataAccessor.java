package dev.cryo.switchboard.mixin;

import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Fabric's {@code EventPhaseData} is package-private, so it's named by string. */
@Mixin(targets = "net.fabricmc.fabric.impl.base.event.EventPhaseData", remap = false)
public interface EventPhaseDataAccessor {
	@Accessor("id")
	Identifier switchboard$id();

	@Accessor("listeners")
	Object[] switchboard$getListeners();

	@Accessor("listeners")
	void switchboard$setListeners(Object[] listeners);
}
