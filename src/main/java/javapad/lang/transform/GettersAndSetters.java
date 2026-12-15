package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.Names;
import javapad.lang.SourceChange;
import com.sun.source.tree.VariableTree;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.VariableElement;

// Source > Generate Getters and Setters: the accessors the type's fields do not have yet, Eclipse-style.
public class GettersAndSetters {
	public static class Choice {
		public final String label;
		public final String field;
		public final boolean setter;
		public final String methodName;
		public final String typeText;

		Choice(String label, String field, boolean setter, String methodName, String typeText) {
			this.label = label;
			this.field = field;
			this.setter = setter;
			this.methodName = methodName;
			this.typeText = typeText;
		}
	}

	public static class Plan {
		public final List<Choice> choices = new ArrayList<Choice>();
		public String error;
	}

	// The field name with any m/f prefix or leading underscores taken off, as Eclipse's code style does.
	public static String baseName(String field) {
		String base = field;
		while(base.startsWith("_") && base.length() > 1) {
			base = base.substring(1);
		}
		if(base.length() > 2 && (base.charAt(0) == 'm' || base.charAt(0) == 'f') && Character.isUpperCase(base.charAt(1))) {
			base = Character.toLowerCase(base.charAt(1)) + base.substring(2);
		}
		return base;
	}

	public static String getterName(String field, boolean bool) {
		String base = baseName(field);
		if(bool) {
			if(base.length() > 2 && base.startsWith("is") && Character.isUpperCase(base.charAt(2))) {
				return base;
			}
			return "is" + capitalize(base);
		}
		return "get" + capitalize(base);
	}

	public static String setterName(String field) {
		String base = baseName(field);
		if(base.length() > 2 && base.startsWith("is") && Character.isUpperCase(base.charAt(2))) {
			base = base.substring(2);
		}
		return "set" + capitalize(base);
	}

	static String capitalize(String name) {
		return name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
	}

	public static Plan plan(JavaAnalyzer.Result r, int offset) {
		Plan plan = new Plan();
		Generation.Target t = Generation.target(r, offset, "Getters and setters");
		if(t.error != null) {
			plan.error = t.error;
			return plan;
		}
		List<VariableTree> fields = Generation.fields(t);
		if(fields.isEmpty()) {
			plan.error = "The type has no fields to generate accessors for.";
			return plan;
		}
		for(VariableTree field : fields) {
			Element e = Generation.memberElement(r, t, field);
			String name = field.getName().toString();
			String typeText = field.getType() == null ? "Object" : r.text.substring(ClassMembers.startOf(r, field.getType()), ClassMembers.endOf(r, field.getType()));
			boolean bool = e instanceof VariableElement && Generation.isBoolean(((VariableElement)e).asType());
			String getter = getterName(name, bool);
			String setter = setterName(name);
			if(!hasMethod(r, t, getter, 0)) {
				plan.choices.add(new Choice(getter + "() : " + Names.shorten(typeText), name, false, getter, typeText));
			}
			if(!ClassMembers.isFinal(field) && !hasMethod(r, t, setter, 1)) {
				plan.choices.add(new Choice(setter + "(" + Names.shorten(typeText) + ") : void", name, true, setter, typeText));
			}
		}
		if(plan.choices.isEmpty()) {
			plan.error = "Every field already has its getter and setter.";
		}
		return plan;
	}

	static boolean hasMethod(JavaAnalyzer.Result r, Generation.Target t, String name, int params) {
		for(com.sun.source.tree.MethodTree method : ClassMembers.methods(r, t.tree)) {
			if(method.getName().contentEquals(name) && method.getParameters().size() == params) {
				Element e = Generation.memberElement(r, t, method);
				if(e instanceof ExecutableElement) {
					return true;
				}
			}
		}
		return false;
	}

	public static SourceChange generate(JavaAnalyzer.Result r, int offset, List<Choice> picked) {
		if(picked == null || picked.isEmpty()) {
			return SourceChange.refused("Select at least one getter or setter to generate.");
		}
		Generation.Target t = Generation.target(r, offset, "Getters and setters");
		if(t.error != null) {
			return SourceChange.refused(t.error);
		}
		String indent = t.indent;
		List<String> members = new ArrayList<String>();
		for(Choice choice : picked) {
			StringBuilder sb = new StringBuilder();
			if(choice.setter) {
				sb.append(indent).append("public void ").append(choice.methodName).append('(').append(choice.typeText).append(' ').append(choice.field).append(") {\n");
				sb.append(indent).append("\tthis.").append(choice.field).append(" = ").append(choice.field).append(";\n");
			} else {
				sb.append(indent).append("public ").append(choice.typeText).append(' ').append(choice.methodName).append("() {\n");
				sb.append(indent).append("\treturn this.").append(choice.field).append(";\n");
			}
			sb.append(indent).append('}');
			members.add(sb.toString());
		}
		String text = Generation.insert(r, t, null, members);
		String first = ClassMembers.withEndings(r.text, members.get(0));
		int at = text.indexOf(first);
		int select = at < 0 ? 0 : at + first.indexOf(picked.get(0).methodName + "(");
		return SourceChange.of(text, select, picked.get(0).methodName.length());
	}
}
