package dev.cryo.switchboard.core;

import dev.cryo.switchboard.security.CodePolicy;
import java.io.InputStream;
import java.net.URL;
import java.util.Enumeration;
import java.util.Collections;
import java.util.Map;

/**
 * One loader per external module. It defines the module's own classes from memory and hands
 * every other lookup to the core's loader, but only for names {@link CodePolicy} allows, so a
 * module can see the Switchboard API and parts of the JDK and nothing else: not Minecraft, not
 * Fabric, not Mixin, not other mods. Dropping every reference to the loader unloads the module.
 */
final class ModuleClassLoader extends ClassLoader {
	private final Map<String, byte[]> classes;
	private final ClassLoader host;

	ModuleClassLoader(String moduleId, Map<String, byte[]> classes, ClassLoader host) {
		super("switchboard-module-" + moduleId, null);
		this.classes = classes;
		this.host = host;
	}

	@Override
	protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
		synchronized (getClassLoadingLock(name)) {
			Class<?> c = findLoadedClass(name);
			if (c == null) {
				byte[] b = classes.get(name);
				if (b != null) {
					c = defineClass(name, b, 0, b.length);
				} else if (CodePolicy.allowsClass(name)) {
					c = host.loadClass(name);
				} else {
					throw new ClassNotFoundException(name + " is not available to Switchboard modules");
				}
			}
			if (resolve) resolveClass(c);
			return c;
		}
	}

	// No classpath resources at all: modules can't read the core's or the game's files this way.
	@Override
	public URL getResource(String name) {
		return null;
	}

	@Override
	public Enumeration<URL> getResources(String name) {
		return Collections.emptyEnumeration();
	}

	@Override
	public InputStream getResourceAsStream(String name) {
		return null;
	}
}
