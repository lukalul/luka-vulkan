package yt.ren.astatine.compat.host;

import java.util.HashMap;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Translates Minecraft class files between the runtime (intermediary) namespace and a legacy namespace
 * (official obfuscated or named/MCP), so overlay class-file hooks written against legacy
 * names see the classes they expect. Called from the native JVMTI ClassFileLoadHook shim.
 */
public final class CompatRemap {
	private CompatRemap() {
	}

	/**
	 * Bytecode fix-up for overlays that read runtime-namespace class bytes directly (no legacy translation): vanilla call
	 * sites luka's mixins redirected are put back so the overlay's hooks can find them. Returns null when unchanged.
	 */
	public static byte[] restoreOverlaySites(String internalName, byte[] bytes) {
		if (bytes == null || internalName == null) return null;
		// Only the render-pass class: the Minecraft wrapper restore (FrameLimiter) belongs to the legacy path, where an
		// overlay actually hooks Display.update; running it at pre-launch bypassed luka's frame limiter for everyone.
		if (!"net/minecraft/unmapped/C_03140863".equals(internalName)) return null;
		try {
			ClassNode node = new ClassNode();
			new ClassReader(bytes).accept(node, 0);
			boolean changed = restoreClearBeforeHand(node, internalName);
			if (!changed) return null;
			ClassWriter writer = new ClassWriter(0);
			node.accept(writer);
			return writer.toByteArray();
		} catch (Throwable error) {
			System.err.println("[compat] restoreOverlaySites failed for " + internalName + ": " + error);
			return null;
		}
	}

	public static byte[] toLegacy(String internalName, byte[] bytes, int variant) {
		if (bytes == null || internalName == null || !CompatMapping.isRuntimeClass(internalName)) return null;
		try {
			bytes = restoreVanillaSites(bytes, internalName);
			ClassReader reader = new ClassReader(bytes);
			ClassWriter writer = new ClassWriter(0);
			reader.accept(new ClassRemapper(writer, new LegacyRemapper(variant)), 0);
			return writer.toByteArray();
		} catch (Throwable error) {
			System.err.println("[compat] toLegacy failed for " + internalName + ": " + error);
			return null;
		}
	}

	/** Legacy-namespace bytes -> runtime bytes. */
	public static byte[] toRuntime(String internalName, byte[] bytes, int variant) {
		if (bytes == null) return null;
		try {
			ClassReader reader = new ClassReader(bytes);
			ClassWriter writer = new ClassWriter(0);
			reader.accept(new ClassRemapper(writer, new RuntimeRemapper(variant)), 0);
			return writer.toByteArray();
		} catch (Throwable error) {
			System.err.println("[compat] toRuntime failed for " + internalName + ": " + error);
			return null;
		}
	}

	/**
	 * luka's own mixins replace a few vanilla calls with redirect helpers (e.g. Display.update() in Minecraft.resetSize
	 * goes through FrameLimiter, and the depth clear before the hand is wrapped by the shader pack pass). Overlay
	 * bytecode hooks look for the vanilla call inside the game method, so this pass restores the original calls in the
	 * copy handed to overlay transformers. Only runs on the pre-translation copy.
	 */
	private static byte[] restoreVanillaSites(byte[] bytes, String internalName) {
		try {
			ClassNode node = new ClassNode();
			new ClassReader(bytes).accept(node, 0);
			boolean changed = restoreWrappers(node, internalName);
			if (unwrapWrappedMoveEntity(node, internalName)) changed = true;
			if (restoreClearBeforeHand(node, internalName)) changed = true;
			if (!changed) return bytes;
			ClassWriter writer = new ClassWriter(0);
			node.accept(writer);
			return writer.toByteArray();
		} catch (Throwable error) {
			System.err.println("[compat] restoreVanillaSites failed for " + internalName + ": " + error);
			return bytes;
		}
	}

	/**
	 * Mixin @Redirect turns a call into a private handler method (redirect$<hash>$<mixin>$<name>) on the target class;
	 * put the vanilla call back where that handler just forwards to luka's FrameLimiter (Display.update in 1.7.10's
	 * Minecraft.resetSize). Returns true when anything changed.
	 */
	private static boolean restoreWrappers(ClassNode node, String internalName) {
		Map<String, MethodInsnNode> wrappers = new HashMap<>();
		for (MethodNode method : node.methods) {
			if (!method.name.startsWith("redirect$") || !method.desc.equals("()V")) continue;
			InsnList insns = method.instructions;
			MethodInsnNode single = null;
			boolean simple = true;
			for (AbstractInsnNode insn = insns.getFirst(); insn != null; insn = insn.getNext()) {
				if (insn.getOpcode() < 0) continue;
				if (insn.getOpcode() == Opcodes.RETURN) break;
				if (insn(insn) && single == null) {
					single = (MethodInsnNode) insn;
				} else if (insn.getOpcode() != Opcodes.ALOAD && insn.getOpcode() != Opcodes.POP) {
					simple = false;
					break;
				}
			}
			if (simple && single != null) {
				if (single.owner.equals("dev/cbui/render/FrameLimiter") && single.name.equals("displayUpdate")) {
					single.owner = "org/lwjgl/opengl/Display";
					single.name = "update";
				}
				wrappers.put(method.name, single);
			}
		}
		boolean changed = false;
		for (MethodNode method : node.methods) {
			InsnList insns = method.instructions;
			for (AbstractInsnNode insn = insns.getFirst(); insn != null; ) {
				AbstractInsnNode next = insn.getNext();
				if (insn instanceof MethodInsnNode) {
					MethodInsnNode call = (MethodInsnNode) insn;
					if (call.owner.equals("dev/cbui/render/FrameLimiter") && call.name.equals("displayUpdate")
							&& call.desc.equals("()V")) {
						call.owner = "org/lwjgl/opengl/Display";
						call.name = "update";
						changed = true;
					} else if (call.owner.equals(internalName) && wrappers.containsKey(call.name)
							&& call.desc.equals("()V") && insn.getPrevious() instanceof VarInsnNode
							&& insn.getPrevious().getOpcode() == Opcodes.ALOAD) {
						MethodInsnNode target = wrappers.get(call.name);
						insns.remove(insn.getPrevious());
						call.setOpcode(Opcodes.INVOKESTATIC);
						call.owner = target.owner;
						call.name = target.name;
						call.desc = target.desc;
						call.itf = target.itf;
						changed = true;
					}
				}
				insn = next;
			}
		}
		return changed;
	}

	private static boolean insn(AbstractInsnNode node) {
		return node instanceof MethodInsnNode;
	}

	/**
	 * luka's hcfopt mod wraps Entity.moveEntity with MixinExtras @WrapMethod: the method keeps its name as a thin
	 * wrapper calling wrapMethod$...$freeMove, and the vanilla body moves to a synthetic
	 * m_...$mixinextras$wrapped$N method. Overlay hooks land inside the vanilla body, so put that body into the
	 * method under its original name (JVMTI retransform keeps the method table unchanged: only the code is copied).
	 */
	private static boolean unwrapWrappedMoveEntity(ClassNode node, String internalName) {
		if (!"net/minecraft/unmapped/C_42232651".equals(internalName)) return false;
		MethodNode synthetic = null;
		for (MethodNode m : node.methods) {
			if (m.name.startsWith("m_15512507$mixinextras$wrapped$")) {
				synthetic = m;
				break;
			}
		}
		if (synthetic == null) return false;
		int wrapperIndex = -1;
		for (int k = 0; k < node.methods.size(); k++) {
			MethodNode m = node.methods.get(k);
			if (m.name.equals("m_15512507") && m.desc.equals(synthetic.desc)) {
				wrapperIndex = k;
				break;
			}
		}
		if (wrapperIndex < 0) return false;
		MethodNode wrapper = node.methods.get(wrapperIndex);
		MethodNode copy = new MethodNode(wrapper.access, wrapper.name, wrapper.desc, wrapper.signature,
				wrapper.exceptions == null ? null : wrapper.exceptions.toArray(new String[0]));
		synthetic.accept(copy);
		node.methods.set(wrapperIndex, copy);
		return true;
	}

	/**
	 * luka's astatine wraps the depth clear before the hand (GL11.glClear(256) inside EntityRenderer.renderWorld) with a
	 * MixinExtras @WrapOperation handler (astatine$clearBeforeHand); an overlay that hooks the vanilla GL11.glClear call
	 * site (Slinky 1.7.10: postWorldClear_1_7, which dispatches the 3D/2D world events on mask 0x100) would otherwise
	 * only see the 0x4100 clear at the top of the pass. Put a real glClear(256) call back right before the wrapper
	 * invocation; the wrapper still performs the actual clear through its original.call.
	 */
	private static boolean restoreClearBeforeHand(ClassNode node, String internalName) {
		if (!"net/minecraft/unmapped/C_03140863".equals(internalName)) return false;
		boolean changed = false;
		for (MethodNode method : node.methods) {
			InsnList insns = method.instructions;
			for (AbstractInsnNode insn = insns.getFirst(); insn != null; ) {
				AbstractInsnNode next = insn.getNext();
				if (insn instanceof MethodInsnNode) {
					MethodInsnNode call = (MethodInsnNode) insn;
					if (call.owner.equals(internalName) && call.name.contains("clearBeforeHand")
							&& call.desc.startsWith("(I")) {
						InsnList add = new InsnList();
						add.add(new IntInsnNode(Opcodes.SIPUSH, 256));
						add.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "org/lwjgl/opengl/GL11", "glClear", "(I)V", false));
						insns.insertBefore(call, add);
						changed = true;
					}
				}
				insn = next;
			}
		}
		return changed;
	}

	private static final class LegacyRemapper extends Remapper {
		private final int variant;

		LegacyRemapper(int variant) {
			this.variant = variant;
		}

		@Override
		public String map(String internalName) {
			return CompatMapping.classToLegacy(internalName, variant);
		}

		@Override
		public String mapMethodName(String owner, String name, String descriptor) {
			return CompatMapping.memberToLegacy(owner, name, descriptor, variant);
		}

		@Override
		public String mapFieldName(String owner, String name, String descriptor) {
			return CompatMapping.memberToLegacy(owner, name, descriptor, variant);
		}
	}

	private static final class RuntimeRemapper extends Remapper {
		private final int variant;

		RuntimeRemapper(int variant) {
			this.variant = variant;
		}

		@Override
		public String map(String internalName) {
			return CompatMapping.classFromLegacyForAsm(internalName);
		}

		@Override
		public String mapMethodName(String owner, String name, String descriptor) {
			return CompatMapping.memberToRuntime(owner, name, descriptor, variant);
		}

		@Override
		public String mapFieldName(String owner, String name, String descriptor) {
			return CompatMapping.memberToRuntime(owner, name, descriptor, variant);
		}
	}
}
