package dev.cryo.switchboard;

import dev.cryo.switchboard.core.Host;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The real {@link Host}: local chat lines and the game log. Nothing here sends anything to a server. */
final class McHost implements Host {
	static final Logger LOG = LoggerFactory.getLogger("switchboard");

	static void say(String message) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui == null || mc.gui.hud == null) {
			LOG.info(message);
			return;
		}
		mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§3Switchboard §8»§r " + message));
	}

	static String address() {
		ServerData data = Minecraft.getInstance().getCurrentServer();
		return data == null || data.ip == null ? "" : data.ip;
	}

	@Override
	public void print(String moduleId, String message) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui == null || mc.gui.hud == null) return;
		mc.gui.hud.getChat().addClientSystemMessage(Component.literal("§8[§b" + moduleId + "§8]§r " + message));
	}

	@Override
	public void notify(String message) {
		say("§7" + message);
	}

	@Override
	public void log(String message) {
		LOG.info(message);
	}

	@Override
	public String server() {
		return address();
	}
}
