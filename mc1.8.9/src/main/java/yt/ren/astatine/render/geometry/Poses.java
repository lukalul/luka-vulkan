package yt.ren.astatine.render.geometry;

import java.util.ArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.item.ItemStack;
import yt.ren.astatine.Native;
import yt.ren.astatine.render.PoseGate;

/**
 * luka: other players and mobs, recorded once per tick instead of drawn from scratch every frame (native: render/poses.h).
 * What an entity looks like only changes with a tick; in between the graphics card moves the parts. A few things the server can
 * change between two ticks (hurt, items, sneaking) are looked at every frame, so they show as soon as they always did.
 */
public final class Poses {
	/** What one entity's recording was made from. */
	public static final class Body {
		final int id;
		int tick = Integer.MIN_VALUE;
		long look;
		long parts;
		boolean ready;
		/** The turn of head and body the recording ends with. */
		float headYaw, bodyYaw, pitch;
		/** No recording before this tick: the last one met something it cannot hold. */
		int plainUntil = Integer.MIN_VALUE;
		int seen;

		Body(int id) {
			this.id = id;
		}
	}

	/** On the entity (LivingEntityBodyMixin). */
	public interface Holder {
		Body astatine$body();

		void astatine$body(Body body);
	}

	private static final int RETRY_TICKS = 20;
	private static final int KEEP_FRAMES_MS = 3000;
	private static final ArrayList<Holder> HOLDERS = new ArrayList<>();
	private static final ArrayList<Integer> FREE = new ArrayList<>();
	private static int next;
	private static int now;
	private static int swept;
	/** Inside the entity pass, with nothing in the way of recordings. */
	public static boolean open;
	private static Boolean possible;

	/** Counts for the rig: recordings made, bodies shown, bodies drawn the plain way. */
	public static long made, shown, plain;

	private Poses() {
	}

	public static void begin(boolean allowed) {
		if (possible == null) possible = Native.posesPossible();
		open = allowed && possible;
		now = (int) (System.nanoTime() / 1000000L);
		if (now - swept > 1000 || now < swept) {
			swept = now;
			for (int i = HOLDERS.size() - 1; i >= 0; i--) {
				Body body = HOLDERS.get(i).astatine$body();
				if (now - body.seen < KEEP_FRAMES_MS) continue;
				Native.poseFree(body.id);
				FREE.add(body.id);
				HOLDERS.get(i).astatine$body(null);
				HOLDERS.set(i, HOLDERS.get(HOLDERS.size() - 1));
				HOLDERS.remove(HOLDERS.size() - 1);
			}
		}
	}

	/** Lets go of every recording: the world they were made in is gone. */
	public static void clear() {
		for (Holder holder : HOLDERS) {
			Body body = holder.astatine$body();
			Native.poseFree(body.id);
			FREE.add(body.id);
			holder.astatine$body(null);
		}
		HOLDERS.clear();
	}

	public static int id(Body body) {
		return body.id;
	}

	public static void end() {
		open = false;
	}

	/** This entity's recording, or null when it is drawn the plain way now. */
	public static Body of(LivingEntity entity) {
		Minecraft minecraft = Minecraft.getInstance();
		if (entity == minecraft.player || entity == minecraft.getCamera()) return null;
		Holder holder = (Holder) entity;
		Body body = holder.astatine$body();
		if (body == null) {
			body = new Body(FREE.isEmpty() ? next++ : FREE.remove(FREE.size() - 1));
			holder.astatine$body(body);
			HOLDERS.add(holder);
		}
		body.seen = now;
		if (entity.ticks < body.plainUntil && body.plainUntil - entity.ticks <= RETRY_TICKS) {
			plain++;
			return null;
		}
		return body;
	}

	/** What can change between two ticks and has to show at once. */
	public static long look(LivingEntity entity) {
		long look = entity.damagedTimer * 31L + entity.deathTicks;
		look = look * 31L + (entity.isSneaking() ? 1 : 0) + (entity.isInvisible() ? 2 : 0) + (entity.isUsingItem() ? 4 : 0) + (entity.isRiding() ? 8 : 0);
		for (int slot = 0; slot < 5; slot++) {
			ItemStack stack = entity.getEquipment(slot);
			look = look * 1000003L + System.identityHashCode(stack);
		}
		// the server turns a head at once, not with a tick
		return look * 31L + Float.floatToRawIntBits(entity.headYaw);
	}

	/** Draws the entity as it stands at a share of the tick, into a recording (LivingPoseMixin, on every living renderer). */
	public interface Drawing {
		void astatine$draw(LivingEntity entity, float yaw, float share);
	}

	/** Brings the recording up to date; false when this entity cannot be recorded. */
	public static boolean refresh(Body body, LivingEntity entity, long look, float yaw, Drawing drawing) {
		boolean sameTick = body.ready && body.tick == entity.ticks;
		if (sameTick && body.look == look) return true;
		boolean follows = body.ready && body.tick + 1 == entity.ticks && continues(body, entity);
		if (!record(body, entity, yaw, 1.0F, follows ? 1 : 2, drawing)) {
			body.ready = false;
			body.plainUntil = entity.ticks + RETRY_TICKS - (body.id & 7);
			return false;
		}
		long parts = PoseGate.parts;
		if (!(follows || sameTick) || parts != body.parts) record(body, entity, yaw, 0.0F, 0, drawing);
		body.parts = parts;
		body.tick = entity.ticks;
		body.look = look;
		body.headYaw = entity.headYaw;
		body.bodyYaw = entity.bodyYaw;
		body.pitch = entity.pitch;
		body.ready = true;
		return true;
	}

	/** Whether this tick starts as the last recording ended: a head the server turned in between starts at its new angle. */
	private static boolean continues(Body body, LivingEntity entity) {
		return same(body.headYaw, entity.lastHeadYaw) && same(body.bodyYaw, entity.lastBodyYaw) && same(body.pitch, entity.lastPitch);
	}

	private static boolean same(float a, float b) {
		float turn = Math.abs(a - b) % 360.0F;
		return turn < 0.01F || turn > 359.99F;
	}

	private static boolean record(Body body, LivingEntity entity, float yaw, float share, int which, Drawing drawing) {
		made++;
		yt.ren.astatine.render.GL.pushMatrix();
		yt.ren.astatine.render.GL.loadIdentity();
		Native.poseBegin(body.id);
		PoseGate.refused = false;
		PoseGate.parts = 1L;
		PoseGate.recording = true;
		try {
			drawing.astatine$draw(entity, yaw, share);
		} finally {
			PoseGate.recording = false;
			Native.poseEnd(which, !PoseGate.refused);
			yt.ren.astatine.render.GL.popMatrix();
		}
		return !PoseGate.refused;
	}
}
