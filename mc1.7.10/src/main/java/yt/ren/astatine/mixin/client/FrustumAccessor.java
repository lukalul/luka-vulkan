package yt.ren.astatine.mixin.client;

import net.minecraft.client.render.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** luka: the view planes the game computed for this frame's world pass (particle culling reads them). */
@Mixin(Frustum.class)
public interface FrustumAccessor {
	@Accessor("INSTANCE")
	static Frustum astatine$current() {
		throw new AssertionError();
	}
}
