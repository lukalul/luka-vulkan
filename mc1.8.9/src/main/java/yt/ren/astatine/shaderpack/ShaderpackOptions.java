package yt.ren.astatine.shaderpack;

import net.irisshaders.iris.Iris;
import net.irisshaders.iris.shaderpack.ShaderPack;
import net.irisshaders.iris.shaderpack.option.MergedBooleanOption;
import net.irisshaders.iris.shaderpack.option.MergedStringOption;
import net.irisshaders.iris.shaderpack.option.OptionSet;
import net.irisshaders.iris.shaderpack.option.Profile;
import net.irisshaders.iris.shaderpack.option.ProfileSet;
import net.irisshaders.iris.shaderpack.option.menu.OptionMenuBooleanOptionElement;
import net.irisshaders.iris.shaderpack.option.menu.OptionMenuContainer;
import net.irisshaders.iris.shaderpack.option.menu.OptionMenuElement;
import net.irisshaders.iris.shaderpack.option.menu.OptionMenuElementScreen;
import net.irisshaders.iris.shaderpack.option.menu.OptionMenuLinkElement;
import net.irisshaders.iris.shaderpack.option.menu.OptionMenuProfileElement;
import net.irisshaders.iris.shaderpack.option.menu.OptionMenuStringOptionElement;
import net.irisshaders.iris.shaderpack.option.values.MutableOptionValues;
import net.irisshaders.iris.shaderpack.option.values.OptionValues;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * luka: the selected shader pack's own settings (its option screens, values and profiles), for luka's Shaders screen,
 * which calls these by reflection. Same model as Iris's and OptiFine's pack settings: changes are queued
 * ({@link Iris#getShaderPackOptionQueue()}), {@link #apply()} reloads the pack with them (Iris then saves them in
 * {@code shaderpacks/<pack>.txt}), {@link #discard()} forgets them. Profiles are the pack's presets (profile.LOW, ...).
 * Rows are plain string arrays so the menu needs none of these classes: {kind, id, label, value, tooltip}, kind one of
 * "link" (id = sub-screen), "bool", "string", "profile", "empty".
 */
public final class ShaderpackOptions {
	private ShaderpackOptions() {
	}

	private static Optional<ShaderPack> pack() {
		if (ShaderpackApi.current() == null) {
			return Optional.empty();
		}

		return Iris.getCurrentPack();
	}

	/** True when the selected pack is loaded and has settings to show. */
	public static boolean available() {
		return pack().map(p -> p.getMenuContainer() != null).orElse(false);
	}

	/** The rows of a pack screen: null for the main screen, else a link's id. Empty when nothing is loaded. */
	public static List<String[]> screen(String id) {
		Optional<ShaderPack> pack = pack();

		if (pack.isEmpty() || pack.get().getMenuContainer() == null) {
			return Collections.emptyList();
		}

		OptionMenuContainer container = pack.get().getMenuContainer();
		OptionMenuElementScreen screen = id == null ? container.mainScreen : container.subScreens.get(id);

		if (screen == null) {
			return Collections.emptyList();
		}

		Map<String, String> lang = language(pack.get());
		List<String[]> rows = new ArrayList<>();

		for (OptionMenuElement element : screen.elements) {
			if (element instanceof OptionMenuLinkElement link) {
				String target = link.targetScreenId;
				rows.add(new String[] {"link", target, text(lang, "screen." + target, target), "", text(lang, "screen." + target + ".comment", "")});
			} else if (element instanceof OptionMenuBooleanOptionElement bool) {
				String option = bool.optionId;
				String value = Boolean.toString(pendingBoolean(pack.get(), option));
				rows.add(new String[] {"bool", option, text(lang, "option." + option, option), value, text(lang, "option." + option + ".comment", "")});
			} else if (element instanceof OptionMenuStringOptionElement string) {
				String option = string.optionId;
				String value = pendingString(pack.get(), option);
				rows.add(new String[] {"string", option, text(lang, "option." + option, option), valueText(lang, option, value),
					text(lang, "option." + option + ".comment", "")});
			} else if (element instanceof OptionMenuProfileElement) {
				String current = profile();
				rows.add(new String[] {"profile", "profile", text(lang, "profile", "Profile"), current == null ? "Custom" : text(lang, "profile." + current, current),
					text(lang, "profile.comment", "")});
			} else {
				rows.add(new String[] {"empty", "", "", "", ""});
			}
		}

		return rows;
	}

	/** The next (or previous) value of an option, queued. Returns the shown value text, or null if unknown. */
	public static String cycle(String option, boolean back) {
		Optional<ShaderPack> pack = pack();

		if (pack.isEmpty()) {
			return null;
		}

		OptionSet set = pack.get().getShaderPackOptions().getOptionSet();
		MergedBooleanOption bool = set.getBooleanOptions().get(option);

		if (bool != null) {
			boolean next = !pendingBoolean(pack.get(), option);
			Iris.getShaderPackOptionQueue().put(option, Boolean.toString(next));
			return Boolean.toString(next);
		}

		MergedStringOption string = set.getStringOptions().get(option);

		if (string == null) {
			return null;
		}

		List<String> allowed = string.getOption().getAllowedValues();

		if (allowed.isEmpty()) {
			return null;
		}

		int index = allowed.indexOf(pendingString(pack.get(), option));
		int next = Math.floorMod((index < 0 ? 0 : index) + (back ? -1 : 1), allowed.size());
		Iris.getShaderPackOptionQueue().put(option, allowed.get(next));
		return valueText(language(pack.get()), option, allowed.get(next));
	}

	/** The pack's profiles (presets), in the pack's order. */
	public static List<String> profiles() {
		Optional<ShaderPack> pack = pack();
		List<String> names = new ArrayList<>();

		pack.ifPresent(p -> {
			if (p.getMenuContainer() != null) {
				p.getMenuContainer().getProfiles().forEach((name, profile) -> names.add(name));
			}
		});

		return names;
	}

	/** The profile the pending values match, or null ("Custom"). */
	public static String profile() {
		Optional<ShaderPack> pack = pack();

		if (pack.isEmpty() || pack.get().getMenuContainer() == null) {
			return null;
		}

		ProfileSet profiles = pack.get().getMenuContainer().getProfiles();
		OptionSet set = pack.get().getShaderPackOptions().getOptionSet();
		return profiles.scan(set, pendingValues(pack.get())).current.map(p -> p.name).orElse(null);
	}

	/** Queues every value of a profile (preset). Returns null or a short message. */
	public static String applyProfile(String name) {
		Optional<ShaderPack> pack = pack();

		if (pack.isEmpty() || pack.get().getMenuContainer() == null) {
			return "No shader pack is loaded.";
		}

		Profile[] found = new Profile[1];
		pack.get().getMenuContainer().getProfiles().forEach((key, profile) -> {
			if (key.equals(name)) {
				found[0] = profile;
			}
		});

		if (found[0] == null) {
			return "No profile named " + name;
		}

		Iris.queueShaderPackOptionsFromProfile(found[0]);
		return null;
	}

	/** The next profile after the current one (wrapping), queued; returns its shown name. */
	public static String cycleProfile(boolean back) {
		List<String> names = profiles();

		if (names.isEmpty()) {
			return null;
		}

		String current = profile();
		int index = current == null ? -1 : names.indexOf(current);
		String next = names.get(Math.floorMod(index + (back ? -1 : 1), names.size()));
		applyProfile(next);
		return pack().map(p -> text(language(p), "profile." + next, next)).orElse(next);
	}

	/** How many changes wait for {@link #apply()}. */
	public static int pendingCount() {
		return Iris.getShaderPackOptionQueue().size();
	}

	/** Reloads the pack with the queued changes (at the start of the next frame) and saves them. */
	public static void apply() {
		ShaderpackApi.requestReload();
	}

	/** Forgets the queued changes. */
	public static void discard() {
		Iris.clearShaderPackOptionQueue();
	}

	/** Every option back to the pack's default, applied. */
	public static void reset() {
		Iris.clearShaderPackOptionQueue();
		Iris.resetShaderPackOptionsOnNextReload();
		ShaderpackApi.requestReload();
	}

	// ---------- values ----------

	private static OptionValues pendingValues(ShaderPack pack) {
		MutableOptionValues values = pack.getShaderPackOptions().getOptionValues().mutableCopy();
		values.addAll(Iris.getShaderPackOptionQueue());
		return values;
	}

	private static boolean pendingBoolean(ShaderPack pack, String option) {
		String queued = Iris.getShaderPackOptionQueue().get(option);

		if (queued != null) {
			return Boolean.parseBoolean(queued);
		}

		return pack.getShaderPackOptions().getOptionValues().getBooleanValueOrDefault(option);
	}

	private static String pendingString(ShaderPack pack, String option) {
		String queued = Iris.getShaderPackOptionQueue().get(option);

		if (queued != null) {
			return queued;
		}

		return pack.getShaderPackOptions().getOptionValues().getStringValueOrDefault(option);
	}

	// ---------- names from the pack's lang files ----------

	private static Map<String, String> language(ShaderPack pack) {
		try {
			Map<String, String> map = pack.getLanguageMap().getTranslations("en_us");
			if (map == null) {
				map = pack.getLanguageMap().getTranslations("en_US");
			}
			return map == null ? Collections.emptyMap() : map;
		} catch (Throwable missing) {
			return Collections.emptyMap();
		}
	}

	private static String text(Map<String, String> lang, String key, String fallback) {
		String value = lang.get(key);
		return value == null || value.isEmpty() ? fallback : value;
	}

	private static String valueText(Map<String, String> lang, String option, String value) {
		String named = lang.get("value." + option + "." + value);

		if (named != null && !named.isEmpty()) {
			return named;
		}

		String prefix = lang.get("prefix." + option);
		String suffix = lang.get("suffix." + option);
		return (prefix == null ? "" : prefix) + value + (suffix == null ? "" : suffix);
	}
}
