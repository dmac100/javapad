package javapad.lang.transform;


import javapad.lang.ImportEditor;
import javapad.lang.JavaAnalyzer;
import javapad.lang.LineEndings;
import javapad.lang.SourceChange;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.VariableTree;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.Element;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

// Source > Generate hashCode() and equals(), and Source > Generate toString(), over the type's own fields.
// An existing method of the same name is replaced, as in Eclipse.
public class ObjectMethods {
	public static class Plan {
		public final List<String> fields = new ArrayList<String>();
		public String error;
	}

	public static Plan plan(JavaAnalyzer.Result r, int offset) {
		Plan plan = new Plan();
		Generation.Target t = Generation.target(r, offset, "hashCode(), equals() and toString()");
		if(t.error != null) {
			plan.error = t.error;
			return plan;
		}
		for(VariableTree field : Generation.fields(t)) {
			plan.fields.add(field.getName().toString());
		}
		return plan;
	}

	static class Field {
		String name;
		TypeMirror type;
	}

	static List<Field> pickedFields(JavaAnalyzer.Result r, Generation.Target t, List<String> names) {
		List<Field> out = new ArrayList<Field>();
		for(VariableTree tree : Generation.fields(t)) {
			// a null list means every field; an empty one means none were picked
			if(names != null && !names.contains(tree.getName().toString())) {
				continue;
			}
			Element e = Generation.memberElement(r, t, tree);
			Field f = new Field();
			f.name = tree.getName().toString();
			f.type = e instanceof VariableElement ? ((VariableElement)e).asType() : null;
			out.add(f);
		}
		return out;
	}

	public static SourceChange generateToString(JavaAnalyzer.Result r, int offset, List<String> names) {
		Generation.Target t = Generation.target(r, offset, "toString()");
		if(t.error != null) {
			return SourceChange.refused(t.error);
		}
		List<Field> fields = pickedFields(r, t, names);
		String indent = t.indent;
		String className = t.tree.getSimpleName().toString();
		StringBuilder expr = new StringBuilder();
		expr.append('"').append(className).append('[');
		boolean arrays = false;
		for(int i = 0; i < fields.size(); i++) {
			Field f = fields.get(i);
			if(i > 0) {
				expr.append(", ");
			}
			expr.append(f.name).append("=\" + ");
			if(f.type != null && f.type.getKind() == TypeKind.ARRAY) {
				arrays = true;
				expr.append("Arrays.toString(").append(f.name).append(')');
			} else {
				expr.append(f.name);
			}
			expr.append(" + \"");
		}
		expr.append("]\"");
		String member = indent + "@Override\n" + indent + "public String toString() {\n" + indent + "\treturn " + expr + ";\n" + indent + "}";
		List<String> members = new ArrayList<String>();
		members.add(member);
		List<MethodTree> existing = existing(r, t, "toString", 0);
		return replaceOrInsert(r, t, members, existing, arrays ? "java.util.Arrays" : null, "toString");
	}

	public static SourceChange generateHashEquals(JavaAnalyzer.Result r, int offset, List<String> names) {
		Generation.Target t = Generation.target(r, offset, "hashCode() and equals()");
		if(t.error != null) {
			return SourceChange.refused(t.error);
		}
		List<Field> fields = pickedFields(r, t, names);
		String indent = t.indent;
		String className = t.tree.getSimpleName().toString();
		boolean arrays = false;
		for(Field f : fields) {
			if(f.type != null && f.type.getKind() == TypeKind.ARRAY) {
				arrays = true;
			}
		}
		StringBuilder eq = new StringBuilder();
		eq.append(indent).append("@Override\n");
		eq.append(indent).append("public boolean equals(Object o) {\n");
		eq.append(indent).append("\tif(this == o) {\n");
		eq.append(indent).append("\t\treturn true;\n");
		eq.append(indent).append("\t}\n");
		eq.append(indent).append("\tif(o == null || getClass() != o.getClass()) {\n");
		eq.append(indent).append("\t\treturn false;\n");
		eq.append(indent).append("\t}\n");
		eq.append(indent).append("\t").append(className).append(" other = (").append(className).append(")o;\n");
		if(fields.isEmpty()) {
			eq.append(indent).append("\treturn true;\n");
		} else {
			eq.append(indent).append("\treturn ");
			for(int i = 0; i < fields.size(); i++) {
				if(i > 0) {
					eq.append(" &&\n").append(indent).append("\t\t\t");
				}
				eq.append(comparison(fields.get(i)));
			}
			eq.append(";\n");
		}
		eq.append(indent).append('}');
		StringBuilder hc = new StringBuilder();
		hc.append(indent).append("@Override\n");
		hc.append(indent).append("public int hashCode() {\n");
		if(fields.isEmpty()) {
			hc.append(indent).append("\treturn 1;\n");
		} else {
			hc.append(indent).append("\tint result = 1;\n");
			for(Field f : fields) {
				hc.append(indent).append("\tresult = 31 * result + ").append(hash(f)).append(";\n");
			}
			hc.append(indent).append("\treturn result;\n");
		}
		hc.append(indent).append('}');
		List<String> members = new ArrayList<String>();
		members.add(eq.toString());
		members.add(hc.toString());
		List<MethodTree> existing = new ArrayList<MethodTree>();
		existing.addAll(existing(r, t, "equals", 1));
		existing.addAll(existing(r, t, "hashCode", 0));
		return replaceOrInsert(r, t, members, existing, arrays ? "java.util.Arrays" : null, "equals");
	}

	static String comparison(Field f) {
		String other = "other." + f.name;
		if(f.type == null) {
			return f.name + " == " + other;
		}
		switch(f.type.getKind()) {
			case BOOLEAN:
			case BYTE:
			case SHORT:
			case INT:
			case CHAR:
			case LONG:
				return f.name + " == " + other;
			case FLOAT:
				return "Float.compare(" + f.name + ", " + other + ") == 0";
			case DOUBLE:
				return "Double.compare(" + f.name + ", " + other + ") == 0";
			case ARRAY:
				return "Arrays.equals(" + f.name + ", " + other + ")";
			default:
				return "(" + f.name + " == null ? " + other + " == null : " + f.name + ".equals(" + other + "))";
		}
	}

	static String hash(Field f) {
		if(f.type == null) {
			return f.name + ".hashCode()";
		}
		switch(f.type.getKind()) {
			case BOOLEAN:
				return "(" + f.name + " ? 1231 : 1237)";
			case BYTE:
			case SHORT:
			case INT:
			case CHAR:
				return f.name;
			case LONG:
				return "(int)(" + f.name + " ^ (" + f.name + " >>> 32))";
			case FLOAT:
				return "Float.floatToIntBits(" + f.name + ")";
			case DOUBLE:
				return "(int)(Double.doubleToLongBits(" + f.name + ") ^ (Double.doubleToLongBits(" + f.name + ") >>> 32))";
			case ARRAY:
				return "Arrays.hashCode(" + f.name + ")";
			default:
				return "(" + f.name + " == null ? 0 : " + f.name + ".hashCode())";
		}
	}

	static List<MethodTree> existing(JavaAnalyzer.Result r, Generation.Target t, String name, int params) {
		List<MethodTree> out = new ArrayList<MethodTree>();
		for(MethodTree method : ClassMembers.methods(r, t.tree)) {
			if(method.getName().contentEquals(name) && method.getParameters().size() == params) {
				out.add(method);
			}
		}
		return out;
	}

	// Replaces the existing methods (the new ones go where the first of them was), or inserts at the end of the type.
	static SourceChange replaceOrInsert(JavaAnalyzer.Result r, Generation.Target t, List<String> members, List<MethodTree> existing, String arrayImport, String selectMethod) {
		String text = r.text;
		String joined = String.join("\n\n", members);
		String result;
		if(existing.isEmpty()) {
			result = Generation.insert(r, t, null, members);
		} else {
			List<int[]> ranges = new ArrayList<int[]>();
			for(MethodTree method : existing) {
				int from = ClassMembers.startOf(r, method);
				int to = ClassMembers.endOf(r, method);
				int before = from;
				while(before > 0 && Character.isWhitespace(text.charAt(before - 1))) {
					before--;
				}
				ranges.add(new int[] {before, to});
			}
			ranges.sort((a, b) -> Integer.compare(a[0], b[0]));
			StringBuilder sb = new StringBuilder(text);
			int insertAt = ranges.get(0)[0];
			for(int i = ranges.size() - 1; i >= 0; i--) {
				sb.delete(ranges.get(i)[0], ranges.get(i)[1]);
			}
			String nl = LineEndings.of(text);
			if(insertAt > 0 && text.charAt(insertAt - 1) == '{') {
				sb.insert(insertAt, ClassMembers.withEndings(text, "\n" + joined));
			} else {
				sb.insert(insertAt, ClassMembers.withEndings(text, "\n\n" + joined));
			}
			result = sb.toString();
			if(result.contains("\r\n") && !nl.equals("\n")) {
				// withEndings already converted the inserted part
			}
		}
		if(arrayImport != null) {
			ImportEditor.Edit edit = ImportEditor.addImport(result, arrayImport, "java.util");
			if(edit != null) {
				result = ImportEditor.apply(result, edit);
			}
		}
		int at = result.indexOf(ClassMembers.withEndings(r.text, members.get(0)));
		int select = at < 0 ? 0 : at + members.get(0).indexOf(selectMethod + "(");
		return SourceChange.of(result, select, selectMethod.length());
	}
}
