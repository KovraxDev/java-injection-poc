package dev.cryo.switchboard.api;

import java.util.List;

@FunctionalInterface
public interface TooltipListener {
	/**
	 * @param itemName the item's display name as plain text
	 * @param lines    the existing tooltip lines as plain text (read only)
	 * @param add      lines to append; § colour codes are supported
	 */
	void onTooltip(String itemName, List<String> lines, List<String> add);
}
