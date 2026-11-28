package dev.cryo.switchboard.mixin;

import dev.cryo.switchboard.realmods.EventLedger;
import dev.cryo.switchboard.realmods.LedgerEvent;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every Fabric event is an {@code ArrayBackedEvent}. This records each registration (and who made
 * it) on the event, and gives {@link EventLedger} the handful of internals it needs to rebuild the
 * event without a muted mod's listeners. Checked against fabric-api-base 2.0.4.
 */
@Mixin(targets = "net.fabricmc.fabric.impl.base.event.ArrayBackedEvent", remap = false)
public abstract class ArrayBackedEventMixin<T> implements LedgerEvent {
	@Shadow @Final private Object lock;
	@Shadow private T[] handlers;
	@Shadow @Final private List<?> sortedPhases;

	@Shadow
	private void rebuildInvoker(int newLength) {
		throw new AssertionError();
	}

	@Unique
	private final List<EventLedger.Entry> switchboard$entries = new ArrayList<>();

	@Inject(method = "register(Lnet/minecraft/resources/Identifier;Ljava/lang/Object;)V", at = @At("TAIL"), require = 1)
	private void switchboard$recordListener(Identifier phase, Object listener, CallbackInfo ci) {
		EventLedger.registered(this, phase, listener);
	}

	@Override
	public Object switchboard$lock() {
		return lock;
	}

	@Override
	public List<EventLedger.Entry> switchboard$entries() {
		return switchboard$entries;
	}

	@Override
	public List<?> switchboard$phases() {
		return sortedPhases;
	}

	@Override
	public Identifier switchboard$phaseId(Object phase) {
		return ((EventPhaseDataAccessor) phase).switchboard$id();
	}

	@Override
	public Object[] switchboard$listeners(Object phase) {
		return ((EventPhaseDataAccessor) phase).switchboard$getListeners();
	}

	@Override
	public void switchboard$setListeners(Object phase, Object[] listeners) {
		((EventPhaseDataAccessor) phase).switchboard$setListeners(listeners);
	}

	@Override
	public Object[] switchboard$handlers() {
		return handlers;
	}

	@Override
	public void switchboard$rebuild(int handlerCount) {
		rebuildInvoker(handlerCount);
	}
}
