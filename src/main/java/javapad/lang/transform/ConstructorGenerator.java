package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.Names;
import javapad.lang.SourceChange;
import com.sun.source.tree.VariableTree;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javapad.lang.transform.ClassMembers;

// Source > Generate Constructor using Fields, and Source > Add Constructor from Superclass.
public class ConstructorGenerator {
	public static class Choice {
		public final String label;
		public final String field;

		Choice(String field, String label) {
			this.field = field;
			this.label = label;
		}
	}

	public static class FieldPlan {
		public final List<Choice> choices = new ArrayList<Choice>();
		public String error;
	}

	public static class SuperChoice {
		public final String label;
		public final ExecutableElement method;

		SuperChoice(String label, ExecutableElement method) {
			this.label = label;
			this.method = method;
		}
	}

	public static class SuperPlan {
		public final List<SuperChoice> choices = new ArrayList<SuperChoice>();
		public String error;
	}

	public static FieldPlan planFields(JavaAnalyzer.Result r, int offset) {
		FieldPlan plan = new FieldPlan();
		Generation.Target t = Generation.target(r, offset, "Constructors");
		if(t.error != null) {
			plan.error = t.error;
			return plan;
		}
		for(VariableTree field : Generation.fields(t)) {
			String typeText = field.getType() == null ? "Object" : r.text.substring(ClassMembers.startOf(r, field.getType()), ClassMembers.endOf(r, field.getType()));
			plan.choices.add(new Choice(field.getName().toString(), field.getName() + " : " + Names.shorten(typeText)));
		}
		if(plan.choices.isEmpty()) {
			plan.error = "The type has no fields to initialize.";
		}
		return plan;
	}

	public static SourceChange generateUsingFields(JavaAnalyzer.Result r, int offset, List<String> fieldNames) {
		if(fieldNames == null || fieldNames.isEmpty()) {
			return SourceChange.refused("Select at least one field for the constructor.");
		}
		Generation.Target t = Generation.target(r, offset, "Constructors");
		if(t.error != null) {
			return SourceChange.refused(t.error);
		}
		List<VariableTree> fields = new ArrayList<VariableTree>();
		for(VariableTree field : Generation.fields(t)) {
			if(fieldNames.contains(field.getName().toString())) {
				fields.add(field);
			}
		}
		if(fields.isEmpty()) {
			return SourceChange.refused("None of the selected fields is in the type.");
		}
		List<String> wanted = new ArrayList<String>();
		for(VariableTree field : fields) {
			Element e = Generation.memberElement(r, t, field);
			wanted.add(e instanceof VariableElement ? r.types.erasure(((VariableElement)e).asType()).toString() : "");
		}
		for(com.sun.source.tree.MethodTree method : ClassMembers.methods(r, t.tree)) {
			if(!method.getName().contentEquals("<init>")) {
				continue;
			}
			Element e = Generation.memberElement(r, t, method);
			if(e instanceof ExecutableElement) {
				List<String> have = new ArrayList<String>();
				for(VariableElement p : ((ExecutableElement)e).getParameters()) {
					have.add(r.types.erasure(p.asType()).toString());
				}
				if(have.equals(wanted)) {
					return SourceChange.refused("A constructor with those parameters already exists.");
				}
			}
		}
		String indent = t.indent;
		String className = t.tree.getSimpleName().toString();
		StringBuilder sb = new StringBuilder();
		sb.append(indent).append("public ").append(className).append('(');
		for(int i = 0; i < fields.size(); i++) {
			if(i > 0) {
				sb.append(", ");
			}
			VariableTree field = fields.get(i);
			String typeText = r.text.substring(ClassMembers.startOf(r, field.getType()), ClassMembers.endOf(r, field.getType()));
			sb.append(typeText).append(' ').append(field.getName());
		}
		sb.append(") {\n");
		for(VariableTree field : fields) {
			sb.append(indent).append("\tthis.").append(field.getName()).append(" = ").append(field.getName()).append(";\n");
		}
		sb.append(indent).append('}');
		String member = sb.toString();
		List<String> members = new ArrayList<String>();
		members.add(member);
		String text = Generation.insert(r, t, null, members);
		int at = text.indexOf(ClassMembers.withEndings(r.text, member));
		int select = at < 0 ? 0 : at + member.indexOf(className + "(");
		return SourceChange.of(text, select, className.length());
	}

	public static SuperPlan planSuper(JavaAnalyzer.Result r, int offset) {
		SuperPlan plan = new SuperPlan();
		Generation.Target t = Generation.target(r, offset, "Constructors");
		if(t.error != null) {
			plan.error = t.error;
			return plan;
		}
		TypeMirror sup = t.element.getSuperclass();
		if(sup == null || sup.getKind() != javax.lang.model.type.TypeKind.DECLARED) {
			plan.error = "The type has no superclass with constructors to add.";
			return plan;
		}
		TypeElement supElement = (TypeElement)((DeclaredType)sup).asElement();
		if(supElement.getQualifiedName().contentEquals("java.lang.Object")) {
			plan.error = "The superclass is Object, which needs no constructor call.";
			return plan;
		}
		Set<String> existing = new LinkedHashSet<String>();
		for(com.sun.source.tree.MethodTree method : ClassMembers.methods(r, t.tree)) {
			if(method.getName().contentEquals("<init>")) {
				Element e = Generation.memberElement(r, t, method);
				if(e instanceof ExecutableElement) {
					existing.add(ClassMembers.signature((ExecutableElement)e, r).substring(ClassMembers.signature((ExecutableElement)e, r).indexOf('(')));
				}
			}
		}
		for(Element e : supElement.getEnclosedElements()) {
			if(e.getKind() != ElementKind.CONSTRUCTOR) {
				continue;
			}
			ExecutableElement m = (ExecutableElement)e;
			if(m.getModifiers().contains(javax.lang.model.element.Modifier.PRIVATE)) {
				continue;
			}
			String sig = ClassMembers.signature(m, r);
			if(existing.contains(sig.substring(sig.indexOf('(')))) {
				continue;
			}
			StringBuilder label = new StringBuilder(supElement.getSimpleName().toString()).append('(');
			boolean first = true;
			for(VariableElement p : m.getParameters()) {
				if(!first) {
					label.append(", ");
				}
				first = false;
				label.append(Names.shorten(p.asType().toString()));
			}
			plan.choices.add(new SuperChoice(label.append(')').toString(), m));
		}
		if(plan.choices.isEmpty()) {
			plan.error = "The superclass has no constructor that is not already there.";
		}
		return plan;
	}

	public static SourceChange generateSuper(JavaAnalyzer.Result r, int offset, List<SuperChoice> picked) {
		if(picked == null || picked.isEmpty()) {
			return SourceChange.refused("Select at least one constructor to add.");
		}
		Generation.Target t = Generation.target(r, offset, "Constructors");
		if(t.error != null) {
			return SourceChange.refused(t.error);
		}
		SourceTypes types = new SourceTypes(r, SourceTypes.enclosingTypes(r, t.path));
		String indent = t.indent;
		String className = t.tree.getSimpleName().toString();
		List<String> members = new ArrayList<String>();
		for(SuperChoice choice : picked) {
			ExecutableElement m = choice.method;
			javax.lang.model.type.ExecutableType substituted = null;
			try {
				substituted = (javax.lang.model.type.ExecutableType)r.types.asMemberOf((DeclaredType)t.element.getSuperclass(), m);
			} catch(Exception ex) {
				// keep the declared types
			}
			StringBuilder sb = new StringBuilder();
			sb.append(indent).append("public ").append(className).append('(');
			List<String> argNames = new ArrayList<String>();
			boolean first = true;
			int index = 0;
			for(VariableElement p : m.getParameters()) {
				if(!first) {
					sb.append(", ");
				}
				first = false;
				String pname = p.getSimpleName().toString();
				if(pname.matches("arg\\d+")) {
					pname = "a" + argNames.size();
				}
				argNames.add(pname);
				TypeMirror ptypeMirror = substituted != null && index < substituted.getParameterTypes().size() ? substituted.getParameterTypes().get(index) : p.asType();
				String ptype;
				if(m.isVarArgs() && index == m.getParameters().size() - 1) {
					ptype = types.render(((javax.lang.model.type.ArrayType)ptypeMirror).getComponentType()) + "...";
				} else {
					ptype = types.render(ptypeMirror);
				}
				sb.append(ptype).append(' ').append(pname);
				index++;
			}
			sb.append(')');
			Set<String> thrown = new LinkedHashSet<String>();
			for(TypeMirror th : m.getThrownTypes()) {
				thrown.add(types.render(th));
			}
			if(!thrown.isEmpty()) {
				sb.append(" throws ").append(String.join(", ", thrown));
			}
			sb.append(" {\n");
			sb.append(indent).append("\tsuper(").append(String.join(", ", argNames)).append(");\n");
			sb.append(indent).append('}');
			members.add(sb.toString());
		}
		String text = Generation.insert(r, t, types, members);
		int at = text.indexOf(ClassMembers.withEndings(r.text, members.get(0)));
		int select = at < 0 ? 0 : at + members.get(0).indexOf(className + "(");
		return SourceChange.of(text, select, className.length());
	}
}
