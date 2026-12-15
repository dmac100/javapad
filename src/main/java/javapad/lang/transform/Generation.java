package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;

// What the generation commands check before they start: the cursor must be in a named class-like type that can
// hold generated members, and the fields they would generate for are its own non-static fields.
public class Generation {
	public static class Target {
		public JavaAnalyzer.Result result;
		public TreePath path;
		public ClassTree tree;
		public TypeElement element;
		public String indent;
		public String error;
	}

	public static Target target(JavaAnalyzer.Result r, int offset, String what) {
		Target t = new Target();
		t.result = r;
		t.path = ClassMembers.typeAt(r, offset);
		if(t.path == null) {
			t.error = "Put the cursor inside a type first.";
			return t;
		}
		t.tree = (ClassTree)t.path.getLeaf();
		Element e = ClassMembers.element(r, t.path);
		if(!(e instanceof TypeElement) || t.tree.getSimpleName().length() == 0) {
			t.error = "Generated members can only be added to a named type.";
			return t;
		}
		t.element = (TypeElement)e;
		Tree.Kind kind = t.tree.getKind();
		if(kind == Tree.Kind.ENUM || kind == Tree.Kind.ANNOTATION_TYPE || kind == Tree.Kind.INTERFACE || kind == Tree.Kind.RECORD) {
			t.error = what + " cannot be generated in a " + kindName(kind) + ".";
			return t;
		}
		t.indent = ClassMembers.memberIndent(r, t.path);
		return t;
	}

	static String kindName(Tree.Kind kind) {
		switch(kind) {
			case ENUM:
				return "enum";
			case INTERFACE:
				return "interface";
			case ANNOTATION_TYPE:
				return "@interface";
			case RECORD:
				return "record";
			default:
				return "type";
		}
	}

	// The type's own non-static fields, as written.
	public static List<com.sun.source.tree.VariableTree> fields(Target t) {
		List<com.sun.source.tree.VariableTree> out = new ArrayList<com.sun.source.tree.VariableTree>();
		for(com.sun.source.tree.VariableTree field : ClassMembers.fields(t.result, t.tree)) {
			if(!ClassMembers.isStatic(field)) {
				out.add(field);
			}
		}
		return out;
	}

	// The element of a field or method member of the target type, or null.
	public static Element memberElement(JavaAnalyzer.Result r, Target t, Tree member) {
		return ClassMembers.element(r, new TreePath(t.path, member));
	}

	// True when the type is the given kind of declaration.
	public static boolean kindIs(Target t, Tree.Kind kind) {
		return t.tree.getKind() == kind;
	}

	public static boolean isBoolean(javax.lang.model.type.TypeMirror type) {
		if(type.getKind() == TypeKind.BOOLEAN) {
			return true;
		}
		return type.toString().equals("java.lang.Boolean");
	}

	// Applies the imports the rendering noted, then inserts the members at the end of the type body.
	// Returns the new text; selectName is where selectLength at the first member's name should be taken from.
	public static String insert(JavaAnalyzer.Result r, Target t, SourceTypes types, List<String> members) {
		String text = r.text;
		ClassTree type = t.tree;
		int open = ClassMembers.openBrace(r, type);
		int close = ClassMembers.closeBrace(r, type);
		int delta = types == null ? 0 : types.importDelta(text, open);
		if(types != null) {
			text = types.applyImports(text);
		}
		return ClassMembers.insertMembers(text, open + delta, close + delta, ClassMembers.typeIndent(r, type), members);
	}

}
