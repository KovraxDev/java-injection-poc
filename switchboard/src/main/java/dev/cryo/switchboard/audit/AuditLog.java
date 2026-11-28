package dev.cryo.switchboard.audit;

import dev.cryo.switchboard.security.Crypto;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Append-only record of every load, enable, disable, unload, refusal and policy change.
 *
 * <p>Each line is {@code time TAB event TAB detail TAB chain}, where chain is the SHA-256 of the
 * previous line's chain plus this line. Editing or deleting a line in the middle breaks every chain
 * after it, which {@link #verify()} reports. It detects careless edits; anyone who can write the file
 * can also rewrite the whole chain, so it is a transparency aid, not proof.
 */
public final class AuditLog {
	private static final String GENESIS = "0".repeat(64);
	private final Path file;
	private final Deque<String> recent = new ArrayDeque<>();
	private String chain = GENESIS;

	public AuditLog(Path file) {
		this.file = file;
		try {
			Files.createDirectories(file.getParent());
			if (Files.isRegularFile(file)) {
				for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
					int tab = line.lastIndexOf('\t');
					if (tab > 0) chain = line.substring(tab + 1);
					remember(line);
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	public synchronized void append(String event, String detail) {
		String body = Instant.now() + "\t" + clean(event) + "\t" + clean(detail);
		chain = Crypto.sha256(chain + "\n" + body);
		String line = body + "\t" + chain;
		try {
			Files.writeString(file, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		remember(line);
	}

	private void remember(String line) {
		recent.addLast(line);
		while (recent.size() > 50) recent.removeFirst();
	}

	private static String clean(String s) {
		return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
	}

	/** @return the newest {@code n} entries without their chain column, oldest first */
	public synchronized List<String> recent(int n) {
		List<String> all = new ArrayList<>(recent);
		List<String> out = new ArrayList<>();
		for (String line : all.subList(Math.max(0, all.size() - n), all.size())) {
			int tab = line.lastIndexOf('\t');
			out.add(tab > 0 ? line.substring(0, tab) : line);
		}
		return out;
	}

	/** @return the 1-based line number of the first entry whose chain doesn't match, or -1 if all match */
	public synchronized int verify() {
		try {
			if (!Files.isRegularFile(file)) return -1;
			String c = GENESIS;
			int n = 0;
			for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
				n++;
				int tab = line.lastIndexOf('\t');
				if (tab < 0) return n;
				c = Crypto.sha256(c + "\n" + line.substring(0, tab));
				if (!c.equals(line.substring(tab + 1))) return n;
			}
			return -1;
		} catch (IOException e) {
			return 0;
		}
	}
}
