package dev.cryo.switchboard.realmods;

import java.util.List;
import net.minecraft.resources.Identifier;

/**
 * What {@link EventLedger} needs from a Fabric {@code ArrayBackedEvent}. The event class gets this
 * interface from {@code ArrayBackedEventMixin}; phases are passed around as plain objects because
 * Fabric's {@code EventPhaseData} is package-private.
 */
public interface LedgerEvent {
	Object switchboard$lock();

	/** Every registration this event has seen, in order. Guarded by the event's lock. */
	List<EventLedger.Entry> switchboard$entries();

	/** The event's phases, in the order the invoker calls them. */
	List<?> switchboard$phases();

	Identifier switchboard$phaseId(Object phase);

	Object[] switchboard$listeners(Object phase);

	void switchboard$setListeners(Object phase, Object[] listeners);

	/** The array the current invoker was built from. */
	Object[] switchboard$handlers();

	/** Rebuilds {@code handlers} from the phases and makes a new invoker. */
	void switchboard$rebuild(int handlerCount);
}
