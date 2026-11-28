package dev.cryo.switchboard.api;

/**
 * A toggleable feature. A module never touches the game directly: everything goes through the
 * {@link ModuleContext} it is handed in {@link #enable}, and everything registered there is removed
 * by the core when the module is disabled, even if {@link #disable} throws or forgets something.
 *
 * <p>External modules need a public no-argument constructor and a {@code switchboard-module.properties}
 * at the root of their jar (id, name, version, main, and optionally allowedOn).
 */
public interface SwitchboardModule {
	/** Register hooks and set up state. Called on the client thread at a safe point. */
	void enable(ModuleContext ctx);

	/** Release anything not registered through the context. Hooks are removed for you afterwards. */
	default void disable() {}
}
