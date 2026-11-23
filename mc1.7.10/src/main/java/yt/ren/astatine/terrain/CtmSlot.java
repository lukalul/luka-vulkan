package yt.ren.astatine.terrain;

/**
 * One spare reference on every Block and block atlas sprite, added by mixin, so connected textures find the rules for
 * a face without a map lookup. A block's slot holds a CtmBlockRules, a sprite's slot a CtmTextureRules, otherwise null.
 */
public interface CtmSlot {
	Object astatine$ctm();

	void astatine$setCtm(Object value);
}
