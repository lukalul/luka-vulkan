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

	/** Runtime bytes -> legacy-namespace bytes. Returns null when the class is not a mapped Minecraft class. */
	/**
	 * Bytecode fix-up for overlays that read runtime-namespace class bytes directly (no legacy translation): vanilla call
	 * sites luka's mixins redirected are put back so the overlay's hooks can find them. Returns null when unchanged.
	 */
	public static byte[] restoreOverlaySites(String internalName, byte[] bytes) {
		if (bytes == null || internalName == null || !"net/minecraft/unmapped/C_03140863".equals(internalName)) return null;
		try {
			ClassNode node = new ClassNode();
			new ClassReader(bytes).accept(node, 0);
			if (!restoreClearBeforeHand(node, internalName)) return null;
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
			byte[] result = writer.toByteArray();
			if (internalName.equals("net/minecraft/client/Minecraft")) {
				try {
					java.nio.file.Files.write(java.nio.file.Paths.get("D:/Temp/compat-legacy-Minecraft.class"), result);
				} catch (Throwable ignored) {
				}
			}
			return result;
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
			byte[] result = writer.toByteArray();
			if ("net/minecraft/client/Minecraft".equals(internalName)) {
				try {
					java.nio.file.Files.write(java.nio.file.Paths.get("D:/Temp/compat-post-Minecraft.class"), result);
				} catch (Throwable ignored) {
				}
			}
			return result;
		} catch (Throwable error) {
			System.err.println("[compat] toRuntime failed for " + internalName + ": " + error);
			return null;
		}
	}

	/**
	 * luka's own mixins replace a few vanilla calls with redirect helpers (e.g. Display.update() in updateDisplay goes
	 * through FrameLimiter). Overlay bytecode hooks look for the vanilla call inside the game method, so this pass
	 * restores the original call in the copy handed to overlay transformers. Only runs on the pre-translation copy.
	 */
	private static byte[] restoreVanillaSites(byte[] bytes, String internalName) {
		try {
			ClassNode node = new ClassNode();
			new ClassReader(bytes).accept(node, 0);
			Map<String, MethodInsnNode> wrappers = new HashMap<>();
			for (MethodNode method : node.methods) {
				if (!method.name.startsWith("redirect$") || !method.desc.equals("()V")) continue;
				InsnList insns = method.instructions;
				MethodInsnNode single = null;
				boolean simple = true;
				for (AbstractInsnNode insn = insns.getFirst(); insn != null; insn = insn.getNext()) {
					if (insn.getOpcode() < 0) continue;
					if (insn.getOpcode() == Opcodes.RETURN) break;
					if (insn instanceof MethodInsnNode && single == null) {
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
	 * luka's hcfopt mod wraps Entity.moveEntity with MixinExtras @WrapMethod: the method keeps its name as a thin
	 * wrapper calling wrapMethod$...$freeMove, and the vanilla body moves to a synthetic
	 * m_...$mixinextras$wrapped$N method. Overlay hooks land inside the vanilla body, so put that body into the
	 * method under its original name (JVMTI retransform keeps the method table unchanged: only the code is copied).
	 */
	/**
	 * luka's astatine redirects the depth clear before the hand (GlStateManager.clear(256) inside
	 * EntityRenderer.renderWorldPass) through a private helper; an overlay that hooks that vanilla call site would
	 * otherwise land on the wrong clear (the 0x4100 one at the top of the pass, before the camera setup). Put the
	 * vanilla call back in the copy handed to the overlay transformer: the int argument stays on the stack.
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
					if (call.owner.equals(internalName) && call.name.contains("clearBeforeHand") && call.desc.equals("(I)V")) {
						AbstractInsnNode arg = prevReal(insn);
						AbstractInsnNode recv = arg == null ? null : prevReal(arg);
						if (recv instanceof VarInsnNode && recv.getOpcode() == Opcodes.ALOAD && ((VarInsnNode) recv).var == 0) insns.remove(recv);
						call.setOpcode(Opcodes.INVOKESTATIC);
						call.owner = "net/minecraft/unmapped/C_37925375";
						call.name = "m_10221654";
						call.desc = "(I)V";
						call.itf = false;
						changed = true;
					}
				}
				insn = next;
			}
		}
		return changed;
	}

	private static AbstractInsnNode prevReal(AbstractInsnNode insn) {
		AbstractInsnNode p = insn.getPrevious();
		while (p != null && p.getOpcode() < 0) p = p.getPrevious();
		return p;
	}

	private static boolean unwrapWrappedMoveEntity(ClassNode node, String internalName) {
		if (!"net/minecraft/unmapped/C_42232651".equals(internalName)) return false;
		MethodNode synthetic = null;
		int syntheticIndex = -1;
		for (int k = 0; k < node.methods.size(); k++) {
			MethodNode m = node.methods.get(k);
			if (m.name.startsWith("m_15512507$mixinextras$wrapped$")) {
				synthetic = m;
				syntheticIndex = k;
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
