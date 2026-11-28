package dev.cryo.switchboard.core;

import java.util.Locale;

/**
 * Maps a server address to a policy tag. On a tagged server only modules that list the tag in
 * {@code allowedOn} may run; everything else is fully disabled (hooks removed) on join, because
 * Hypixel's Watchdog page says a mod that is still running puts you at risk even when you aren't
 * using its features.
 */
public final class ServerPolicy {
	public static final String HYPIXEL = "hypixel";

	private ServerPolicy() {}

	/** @return the policy tag for this address, or null for servers with no policy */
	public static String tagFor(String address) {
		if (address == null || address.isBlank()) return null;
		String host = address.trim().toLowerCase(Locale.ROOT);
		int colon = host.lastIndexOf(':');
		if (colon > 0 && host.indexOf(':') == colon) host = host.substring(0, colon); // strip :port (not IPv6)
		if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
		for (String domain : new String[] {"hypixel.net", "hypixel.io"}) {
			if (host.equals(domain) || host.endsWith("." + domain)) return HYPIXEL;
		}
		return null;
	}
}
