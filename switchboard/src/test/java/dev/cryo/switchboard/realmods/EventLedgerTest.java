package dev.cryo.switchboard.realmods;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.EventFactory;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Runs under Fabric Loader's JUnit launcher, so these are real Fabric events with Switchboard's
 * mixin applied. If Fabric API changes the internals the mixin relies on, the first test fails.
 */
class EventLedgerTest {
	interface Hook {
		void call(List<String> out);
	}

	/** A listener that says which fake mod it belongs to. */
	record Tagged(String owner, String name) implements Hook {
		@Override
		public void call(List<String> out) {
			out.add(name);
		}
	}

	static final class TestElement implements HudElement {
		int drawn;

		@Override
		public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker delta) {
			drawn++;
		}
	}

	static final Identifier EARLY = Identifier.fromNamespaceAndPath("test", "early");

	Function<Object, String> realOwner;

	@BeforeEach
	void fakeOwners() {
		realOwner = EventLedger.ownerOf;
		EventLedger.ownerOf = l -> l instanceof Tagged t ? t.owner() : Owners.UNKNOWN;
		Owners.setResolverForTests(c -> c == TestElement.class ? "moda" : Owners.UNKNOWN);
	}

	@AfterEach
	void restore() {
		EventLedger.ownerOf = realOwner;
		Owners.setResolverForTests(null);
		Mutes.set(Set.of());
	}

	static Event<Hook> newEvent() {
		return EventFactory.createWithPhases(Hook.class, hooks -> out -> {
			for (Hook h : hooks) h.call(out);
		}, EARLY, Event.DEFAULT_PHASE);
	}

	static List<String> fire(Event<Hook> e) {
		List<String> out = new ArrayList<>();
		e.invoker().call(out);
		return out;
	}

	static void mute(String... ids) {
		Mutes.set(Set.of(ids));
		EventLedger.refresh(Set.of("moda", "modb"));
	}

	@Test
	void mixinIsApplied() {
		assertInstanceOf(LedgerEvent.class, newEvent(), "ArrayBackedEventMixin didn't apply; Fabric API internals may have changed");
	}

	@Test
	void muteRemovesOnlyThatMod() {
		Event<Hook> e = newEvent();
		e.register(new Tagged("moda", "a1"));
		e.register(new Tagged("modb", "b1"));
		e.register(new Tagged("moda", "a2"));
		assertEquals(List.of("a1", "b1", "a2"), fire(e));

		Hook before = e.invoker();
		mute("moda");
		assertNotSame(before, e.invoker(), "invoker should be rebuilt");
		assertEquals(List.of("b1"), fire(e));
		assertEquals(0, EventLedger.active((LedgerEvent) e, "moda"));
		assertEquals(1, EventLedger.active((LedgerEvent) e, "modb"));
	}

	@Test
	void unmuteRestoresOrderAcrossPhases() {
		Event<Hook> e = newEvent();
		e.register(new Tagged("moda", "a-default"));
		e.register(EARLY, new Tagged("modb", "b-early"));
		e.register(new Tagged("modb", "b-default"));
		e.register(EARLY, new Tagged("moda", "a-early"));
		List<String> original = fire(e);
		assertEquals(List.of("b-early", "a-early", "a-default", "b-default"), original);

		mute("moda");
		assertEquals(List.of("b-early", "b-default"), fire(e));
		mute();
		assertEquals(original, fire(e));
		assertEquals(2, EventLedger.active((LedgerEvent) e, "moda"));
	}

	@Test
	void registrationsWhileMutedAreHeldBack() {
		Event<Hook> e = newEvent();
		e.register(new Tagged("moda", "a1"));
		e.register(new Tagged("modb", "b1"));
		mute("moda");
		e.register(new Tagged("moda", "a2"));
		e.register(new Tagged("modb", "b2"));
		assertEquals(List.of("b1", "b2"), fire(e));

		mute();
		assertEquals(List.of("a1", "b1", "a2", "b2"), fire(e));
	}

	@Test
	void sameListenerTwiceIsKeptTwice() {
		Event<Hook> e = newEvent();
		Tagged a = new Tagged("moda", "a");
		e.register(a);
		e.register(new Tagged("modb", "b"));
		e.register(a);
		mute("moda");
		assertEquals(List.of("b"), fire(e));
		mute();
		assertEquals(List.of("a", "b", "a"), fire(e));
	}

	@Test
	void protectedListenersAreNeverTouched() {
		Event<Hook> e = newEvent();
		Hook fabric = out -> out.add("fabric");
		e.register(fabric);
		e.register(new Tagged("moda", "a"));
		mute("moda");
		assertEquals(List.of("fabric"), fire(e));
		assertEquals(1, ((LedgerEvent) e).switchboard$handlers().length);
		assertSame(fabric, ((LedgerEvent) e).switchboard$handlers()[0]);
	}

	@Test
	void hudGateFollowsMutes() {
		TestElement inner = new TestElement();
		HudElement gated = HudLedger.gate(Identifier.fromNamespaceAndPath("moda", "thing"), inner);
		assertNotSame(inner, gated);
		gated.extractRenderState(null, null);
		Mutes.set(Set.of("moda"));
		gated.extractRenderState(null, null);
		Mutes.set(Set.of());
		gated.extractRenderState(null, null);
		assertEquals(2, inner.drawn);
	}
}
