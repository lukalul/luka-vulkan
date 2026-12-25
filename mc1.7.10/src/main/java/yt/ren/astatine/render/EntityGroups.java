package yt.ren.astatine.render;

/**
 * Entity draws are gathered and sorted by state before they go to the graphics card: the solid parts of all of them
 * first, the enchantment shine after that. Drawn one by one, every shining piece makes the card change its depth test and
 * wait for the pixels before it. Off with -Dluka.entityGroups=false.
 */
public final class EntityGroups {
	public static volatile boolean on = !"false".equals(System.getProperty("luka.entityGroups"));

	private EntityGroups() {
	}
}
