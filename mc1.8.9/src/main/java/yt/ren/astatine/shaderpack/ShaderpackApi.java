package yt.ren.astatine.shaderpack;

import com.google.common.base.Throwables;
import net.irisshaders.iris.Iris;
import yt.ren.astatine.config.AstatineConfig;
import yt.ren.astatine.config.AstatineOptions;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * luka: plain static entry points for picking a shader pack from luka's own settings screen, which calls them by
 * reflection (the closed mods never import this renderer). Everything runs on the client thread.
 *
 * <p>The pack folder is {@code <game dir>/shaderpacks}; the choice is stored in {@code config/astatine.json} as
 * {@code shaders.pack} (empty for none) and {@code shaders.enabled}. A choice made here is saved at once and switched
 * to at the start of the next frame.</p>
 */
public final class ShaderpackApi {
	private static final int MAX_MESSAGE = 160;

	private static volatile boolean pending;
	private static volatile String applyError;
	private static volatile String error;

	private ShaderpackApi() {
	}

	/** The shader pack folder, created if it is missing. */
	public static File folder() {
		Path directory = Iris.getShaderpacksDirectory();

		try {
			Files.createDirectories(directory);
		} catch (IOException e) {
			Iris.logger.warn("Failed to create the shaderpacks directory!");
		}

		return directory.toFile();
	}

	/** Folder and .zip names in {@link #folder()}, sorted, without an "off" entry. */
	public static List<String> packs() {
		File[] files = folder().listFiles();
		List<String> names = new ArrayList<>();

		if (files != null) {
			for (File file : files) {
				String name = file.getName();

				if (file.isDirectory() || (file.isFile() && name.toLowerCase().endsWith(".zip"))) {
					names.add(name);
				}
			}
		}

		names.sort(String.CASE_INSENSITIVE_ORDER);
		return Collections.unmodifiableList(names);
	}

	/** The selected pack's name, or null when shaders are off. */
	public static String current() {
		String name = AstatineOptions.SHADER_PACK.get();
		return AstatineOptions.SHADERS_ENABLED.getBoolean() && name != null && !name.isEmpty() ? name : null;
	}

	/**
	 * Selects a pack by its name in {@link #folder()}, or none with null, saves the choice and switches to it at the
	 * start of the next frame. Returns null on success or a short message for the player.
	 */
	/**
	 * luka: why shader packs cannot be used on this system, or null. Linux was blocked until 2.1.23 (the 1.8.0 Linux
	 * library predated the shader pack fixes); the library has been rebuilt since and packs work there,
	 * so nothing is blocked now. Kept for luka's Shaders screen, which asks.
	 */
	public static String unsupportedHere() {
		return null;
	}

	public static String select(String nameOrNull) {
		String name = nameOrNull == null || nameOrNull.isBlank() ? null : nameOrNull.trim();

		if (name != null && unsupportedHere() != null) {
			return unsupportedHere();
		}

		if (name != null) {
			if (!packs().contains(name)) {
				return "Shader pack not found: " + name;
			}

			try {
				if (!Iris.isValidShaderpack(folder().toPath().resolve(name))) {
					return name + " is not a shader pack (no shaders folder)";
				}
			} catch (InvalidPathException e) {
				return "Invalid shader pack name: " + name;
			}
		}

		AstatineOptions.SHADERS_ENABLED.set(true);
		AstatineOptions.SHADER_PACK.set(name == null ? "" : name);
		AstatineConfig.INSTANCE.save();
		applyError = null;
		error = null;

		if (Shaderpacks.isInitialized()) {
			pending = true;
		}

		return null;
	}

	/** luka: reloads the selected pack at the start of the next frame (pack settings changed, see ShaderpackOptions). */
	static void requestReload() {
		applyError = null;
		error = null;

		if (Shaderpacks.isInitialized() && current() != null) {
			pending = true;
		}
	}

	/** True when a pack is loaded and its pipeline is the one drawing the world (false until a world is drawn with it). */
	public static boolean active() {
		return Shaderpacks.isActive();
	}

	/** The last load or compile error for the selected pack, short, or null. */
	public static String lastError() {
		return error;
	}

	/** Called by {@link Shaderpacks#beginFrame()}: applies a choice made since the last frame. */
	static void applyPending() {
		if (!pending) {
			return;
		}

		pending = false;
		Iris.getStoredError(); // forget an error from an earlier pack

		try {
			Iris.reload();
		} catch (Throwable e) {
			Iris.logger.error("Failed to switch shader packs", e);
			applyError = "Could not load the shader pack: " + message(e);
		}

		refreshError();
	}

	/** Called whenever the pack or its pipeline changed (load, reload, dimension change). */
	static void refreshError() {
		String selected = current();

		if (selected == null) {
			error = null;
		} else if (applyError != null) {
			error = applyError;
		} else if (!Shaderpacks.isInitialized() || pending) {
			error = null;
		} else {
			Optional<Exception> stored = Iris.peekStoredError();
			String detail = stored.map(e -> ": " + message(e)).orElse(" (see the game log)");

			if (Iris.getCurrentPack().isEmpty()) {
				error = shorten("Could not load " + selected + detail);
			} else if (Iris.isFallback()) {
				error = shorten("The shader pack failed to compile" + detail);
			} else {
				error = null;
			}
		}
	}

	private static String message(Throwable throwable) {
		Throwable root = Throwables.getRootCause(throwable);
		String text = root.getMessage();

		if (text == null || text.isBlank()) {
			text = root.getClass().getSimpleName();
		}

		int line = text.indexOf('\n');
		return shorten(line >= 0 ? text.substring(0, line) : text);
	}

	private static String shorten(String text) {
		String trimmed = text.trim();
		return trimmed.length() <= MAX_MESSAGE ? trimmed : trimmed.substring(0, MAX_MESSAGE - 3) + "...";
	}

	/**
	 * For a mod that draws something see-through into the world: while a pack renders the world, runs {@code draw} after the
	 * pack's last pass instead, with the matrices of now and the world's depth. True when it was taken over; false when no
	 * pack renders, and the mod draws at once.
	 */
	public static boolean afterPack(Runnable draw) {
		return NameTags.defer(draw);
	}
}
