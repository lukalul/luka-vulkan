package yt.ren.astatine.shaderpack;

/**
 * luka: weather a shader pack is told about, set by luka's Custom Weather card (cbui, by reflection) so the pack's own
 * rain, wetness and snow follow the card instead of the server. A negative value means "use the world's own".
 */
public final class WeatherOverride {
	/** Rain strength 0..1 for the pack's rainStrength / wetness uniforms, or negative for the world's own. */
	public static volatile float rain = -1.0F;
	/** biome_precipitation for the pack: 0 none, 1 rain, 2 snow, or negative for the biome's own. */
	public static volatile int precipitation = -1;

	private WeatherOverride() {}

	public static float rain(float world) {
		float forced = rain;
		return forced < 0.0F ? world : Math.min(1.0F, forced);
	}

	public static int precipitation(int biome) {
		int forced = precipitation;
		return forced < 0 ? biome : forced;
	}
}
