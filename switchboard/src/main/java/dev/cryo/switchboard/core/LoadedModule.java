package dev.cryo.switchboard.core;

import dev.cryo.switchboard.api.SwitchboardModule;
import java.nio.file.Path;
import java.util.function.Supplier;

/** A module the manager knows about: built in, or loaded from a verified jar. */
public final class LoadedModule {
	public enum Source { BUILTIN, JAR }

	private final ModuleManifest manifest;
	private final Source source;
	private final Path jar;
	private final String sha256;
	private final String signer;
	Supplier<SwitchboardModule> factory;
	ModuleClassLoader loader;
	SwitchboardModule instance;
	ContextImpl context;
	boolean policySuspended;
	boolean faulted;

	LoadedModule(ModuleManifest manifest, Source source, Path jar, String sha256, String signer, Supplier<SwitchboardModule> factory, ModuleClassLoader loader) {
		this.manifest = manifest;
		this.source = source;
		this.jar = jar;
		this.sha256 = sha256;
		this.signer = signer;
		this.factory = factory;
		this.loader = loader;
	}

	public ModuleManifest manifest() {
		return manifest;
	}

	public String id() {
		return manifest.id();
	}

	public Source source() {
		return source;
	}

	public Path jar() {
		return jar;
	}

	public String sha256() {
		return sha256;
	}

	public String signer() {
		return signer;
	}

	public boolean enabled() {
		return instance != null;
	}

	public boolean policySuspended() {
		return policySuspended;
	}

	public boolean faulted() {
		return faulted;
	}
}
