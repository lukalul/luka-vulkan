package yt.ren.astatine.compat;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import net.minecraft.client.Minecraft;
import net.minecraft.text.LiteralText;
import org.lwjgl.input.Keyboard;
import yt.ren.astatine.Native;

/**
 * luka (2026-12-02, owner: "a visual 3D meshing displayer that shows what's meshed with what in terrain"): F3 + M writes
 * the terrain meshes around the camera to .minecraft/luka-meshdumps/mesh-*.lkmd (every quad with its layer, facing group
 * and greedy merge size, each section's buffer place and occluder boxes); open it with tools/luka/meshview.html.
 * -Dluka.meshDumpRadius=N sections (default 3, at most 16).
 */
public final class MeshDump {
	private static boolean held;
	private static String running;

	private MeshDump() {
	}

	public static void tick(Minecraft mc) {
		boolean down = mc.screen == null && Keyboard.isKeyDown(Keyboard.KEY_F3) && Keyboard.isKeyDown(Keyboard.KEY_M);
		if (down && !held && running == null && mc.world != null) start(mc);
		held = down;
		if (running == null) return;
		int status = Native.terrainMeshDumpStatus();
		if (status < 2) return;
		String path = running;
		running = null;
		say(mc, status == 4 ? "Mesh dump failed (see the log)" : status == 3
			? "Mesh dump written (some sections were not rebuilt in time): " + path : "Mesh dump written: " + path);
	}

	private static void start(Minecraft mc) {
		File dir = new File(mc.gameDir, "luka-meshdumps");
		if (!dir.isDirectory() && !dir.mkdirs()) {
			say(mc, "Mesh dump: cannot make " + dir);
			return;
		}
		int radius = Math.max(0, Math.min(16, Integer.getInteger("luka.meshDumpRadius", 3)));
		File file = new File(dir, "mesh-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + ".lkmd");
		running = file.getAbsolutePath();
		Native.terrainMeshDump(running, radius);
		say(mc, "Mesh dump: rebuilding the sections within " + radius + " of you...");
	}

	private static void say(Minecraft mc, String text) {
		if (mc.gui != null) mc.gui.getChat().addMessage(new LiteralText(text));
	}
}
