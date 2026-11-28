package dev.cryo.switchboard.security;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Reads every class in a module jar before any of it is defined and lists each reference that
 * {@link CodePolicy} doesn't allow: types, fields, method calls, lambdas and constants.
 */
public final class BytecodeScanner {
	private BytecodeScanner() {}

	/**
	 * @param classes binary name to class bytes, everything in the jar
	 * @return human-readable violations, empty if the jar is acceptable
	 */
	public static List<String> scan(Map<String, byte[]> classes) {
		Set<String> violations = new LinkedHashSet<>();
		for (var e : classes.entrySet()) {
			String cls = e.getKey();
			if (!CodePolicy.allowsModulePackage(cls)) violations.add(cls + ": defines a class in a reserved package");
			try {
				new ClassReader(e.getValue()).accept(new Visitor(cls, classes.keySet(), violations), ClassReader.SKIP_FRAMES);
			} catch (RuntimeException ex) {
				violations.add(cls + ": unreadable class file (" + ex.getClass().getSimpleName() + ")");
			}
		}
		return new ArrayList<>(violations);
	}

	private static final class Visitor extends ClassVisitor {
		private final String cls;
		private final Set<String> own;
		private final Set<String> out;

		Visitor(String cls, Set<String> own, Set<String> out) {
			super(Opcodes.ASM9);
			this.cls = cls;
			this.own = own;
			this.out = out;
		}

		void internal(String internalName) {
			if (internalName != null) typeOf(Type.getObjectType(internalName));
		}

		void descriptor(String desc) {
			if (desc != null) typeOf(Type.getType(desc));
		}

		void typeOf(Type t) {
			switch (t.getSort()) {
				case Type.ARRAY -> typeOf(t.getElementType());
				case Type.METHOD -> {
					typeOf(t.getReturnType());
					for (Type a : t.getArgumentTypes()) typeOf(a);
				}
				case Type.OBJECT -> {
					String name = t.getClassName();
					if (!own.contains(name) && !CodePolicy.allowsClass(name)) out.add(cls + ": uses " + name);
				}
				default -> {}
			}
		}

		void method(String owner, String name, String desc) {
			internal(owner);
			descriptor(desc);
			if (owner.startsWith("[")) return; // array clone() and friends
			String ownerName = Type.getObjectType(owner).getClassName();
			if (!CodePolicy.allowsMethod(ownerName, name)) out.add(cls + ": calls " + ownerName + "." + name);
		}

		void constant(Object value) {
			if (value instanceof Type t) typeOf(t);
			else if (value instanceof Handle h) method(h.getOwner(), h.getName(), h.getDesc());
		}

		@Override
		public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
			internal(superName);
			if (interfaces != null) for (String i : interfaces) internal(i);
		}

		@Override
		public FieldVisitor visitField(int access, String name, String desc, String signature, Object value) {
			descriptor(desc);
			return null;
		}

		@Override
		public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
			descriptor(desc);
			if (exceptions != null) for (String ex : exceptions) internal(ex);
			return new MethodVisitor(Opcodes.ASM9) {
				@Override
				public void visitMethodInsn(int opcode, String owner, String mName, String mDesc, boolean itf) {
					method(owner, mName, mDesc);
				}

				@Override
				public void visitFieldInsn(int opcode, String owner, String fName, String fDesc) {
					internal(owner);
					descriptor(fDesc);
				}

				@Override
				public void visitTypeInsn(int opcode, String type) {
					internal(type);
				}

				@Override
				public void visitMultiANewArrayInsn(String desc, int dims) {
					descriptor(desc);
				}

				@Override
				public void visitLdcInsn(Object value) {
					constant(value);
				}

				@Override
				public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
					internal(type);
				}

				@Override
				public void visitInvokeDynamicInsn(String n, String d, Handle bsm, Object... args) {
					descriptor(d);
					constant(bsm);
					for (Object a : args) constant(a);
				}

				@Override
				public void visitLocalVariable(String n, String d, String sig, Label start, Label end, int index) {
					descriptor(d);
				}
			};
		}
	}
}
