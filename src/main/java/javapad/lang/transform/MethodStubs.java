package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.Names;
import javapad.lang.SourceChange;
import com.sun.source.tree.VariableTree;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;

// Source > Override/Implement Methods and Source > Generate Delegate Methods: stubs of the chosen methods,
// rendered with the types as they mean in this type (a supertype's T becomes what this type binds it to).
public class MethodStubs {
	public static class Choice {
		public final String label;
		public final ExecutableElement method;
		public final boolean required;

		Choice(String label, ExecutableElement method, boolean required) {
			this.label = label;
			this.method = method;
			this.required = required;
		}
	}

	public static class Plan {
		public final List<Choice> choices = new ArrayList<Choice>();
		public String error;
	}

	// Every overridable method of the type's supertypes that it does not declare yet, abstract ones first-class.
	public static Plan planOverride(JavaAnalyzer.Result r, int offset) {
		Plan plan = new Plan();
		Generation.Target t = Generation.target(r, offset, "Method stubs");
		if(t.error != null) {
			plan.error = t.error;
			return plan;
		}
		Set<String> declared = ClassMembers.signatures(r, t.path);
		Map<String, Choice> bySignature = new LinkedHashMap<String, Choice>();
		Set<TypeElement> seen = new HashSet<TypeElement>();
		Deque<TypeElement> queue = new ArrayDeque<TypeElement>();
		seen.add(t.element);
		queue.add(t.element);
		while(!queue.isEmpty()) {
			TypeElement current = queue.poll();
			for(TypeMirror sup : r.types.directSupertypes(current.asType())) {
				if(sup.getKind() != javax.lang.model.type.TypeKind.DECLARED) {
					continue;
				}
				TypeElement supElement = (TypeElement)((DeclaredType)sup).asElement();
				if(!seen.add(supElement)) {
					continue;
				}
				queue.add(supElement);
				for(ExecutableElement m : ElementFilter.methodsIn(supElement.getEnclosedElements())) {
					if(!overridable(r, m, supElement, t.element)) {
						continue;
					}
					String sig = ClassMembers.signature(m, r);
					if(declared.contains(sig) || bySignature.containsKey(sig)) {
						continue;
					}
					boolean required = m.getModifiers().contains(Modifier.ABSTRACT);
					bySignature.put(sig, new Choice(label(r, m, supElement), m, required));
				}
			}
		}
		plan.choices.addAll(bySignature.values());
		plan.choices.sort((a, b) -> a.label.compareTo(b.label));
		if(plan.choices.isEmpty()) {
			plan.error = "There is no method of a supertype left to override or implement.";
		}
		return plan;
	}

	static String label(JavaAnalyzer.Result r, ExecutableElement m, TypeElement owner) {
		StringBuilder sb = new StringBuilder(owner.getSimpleName().toString()).append('.').append(m.getSimpleName()).append('(');
		boolean first = true;
		for(VariableElement p : m.getParameters()) {
			if(!first) {
				sb.append(", ");
			}
			first = false;
			sb.append(Names.shorten(p.asType().toString()));
		}
		return sb.append(')').toString();
	}

	static boolean overridable(JavaAnalyzer.Result r, ExecutableElement m, TypeElement owner, TypeElement target) {
		Set<Modifier> mods = m.getModifiers();
		if(mods.contains(Modifier.PRIVATE) || mods.contains(Modifier.STATIC) || mods.contains(Modifier.FINAL)) {
			return false;
		}
		if(mods.contains(Modifier.PUBLIC) || mods.contains(Modifier.PROTECTED)) {
			return true;
		}
		// package-private: only an override in the same package is one
		return r.elements.getPackageOf(owner).getQualifiedName().equals(r.elements.getPackageOf(target).getQualifiedName());
	}

	public static SourceChange generateOverride(JavaAnalyzer.Result r, int offset, List<Choice> picked) {
		if(picked == null || picked.isEmpty()) {
			return SourceChange.refused("Select at least one method to add.");
		}
		Generation.Target t = Generation.target(r, offset, "Method stubs");
		if(t.error != null) {
			return SourceChange.refused(t.error);
		}
		SourceTypes types = new SourceTypes(r, SourceTypes.enclosingTypes(r, t.path));
		List<String> members = new ArrayList<String>();
		for(Choice choice : picked) {
			members.add(stub(r, types, t.indent, choice.method, t.element.asType(), true, null));
		}
		String text = Generation.insert(r, t, types, members);
		int at = text.indexOf(ClassMembers.withEndings(r.text, members.get(0)));
		int select = at < 0 ? 0 : at + members.get(0).indexOf(picked.get(0).method.getSimpleName().toString() + "(");
		return SourceChange.of(text, select, picked.get(0).method.getSimpleName().toString().length());
	}

	// The fields a delegate can be generated for: own fields whose type has methods.
	public static List<String> delegateFields(JavaAnalyzer.Result r, int offset) {
		List<String> out = new ArrayList<String>();
		Generation.Target t = Generation.target(r, offset, "Delegate methods");
		if(t.error != null) {
			return out;
		}
		for(VariableTree field : Generation.fields(t)) {
			Element e = Generation.memberElement(r, t, field);
			if(e instanceof VariableElement && ((VariableElement)e).asType().getKind() == javax.lang.model.type.TypeKind.DECLARED) {
				out.add(field.getName().toString());
			}
		}
		return out;
	}

	public static Plan planDelegates(JavaAnalyzer.Result r, int offset, String fieldName) {
		Plan plan = new Plan();
		Generation.Target t = Generation.target(r, offset, "Delegate methods");
		if(t.error != null) {
			plan.error = t.error;
			return plan;
		}
		VariableElement fieldElement = null;
		for(VariableTree field : Generation.fields(t)) {
			if(field.getName().contentEquals(fieldName)) {
				Element e = Generation.memberElement(r, t, field);
				if(e instanceof VariableElement) {
					fieldElement = (VariableElement)e;
				}
			}
		}
		if(fieldElement == null) {
			plan.error = "There is no field '" + fieldName + "' in the type.";
			return plan;
		}
		if(fieldElement.asType().getKind() != javax.lang.model.type.TypeKind.DECLARED) {
			plan.error = "The field '" + fieldName + "' has no methods to delegate to.";
			return plan;
		}
		TypeElement fieldType = (TypeElement)((DeclaredType)fieldElement.asType()).asElement();
		Set<String> declared = ClassMembers.signatures(r, t.path);
		Set<String> seen = new LinkedHashSet<String>();
		for(ExecutableElement m : ElementFilter.methodsIn(r.elements.getAllMembers(fieldType))) {
			Set<Modifier> mods = m.getModifiers();
			if(mods.contains(Modifier.STATIC) || mods.contains(Modifier.PRIVATE) || mods.contains(Modifier.FINAL)) {
				continue;
			}
			if(!mods.contains(Modifier.PUBLIC)) {
				continue;
			}
			Element owner = m.getEnclosingElement();
			if(owner instanceof TypeElement && ((TypeElement)owner).getQualifiedName().contentEquals("java.lang.Object")) {
				continue;
			}
			String sig = ClassMembers.signature(m, r);
			if(declared.contains(sig) || !seen.add(sig)) {
				continue;
			}
			plan.choices.add(new Choice(label(r, m, fieldType), m, false));
		}
		plan.choices.sort((a, b) -> a.label.compareTo(b.label));
		if(plan.choices.isEmpty()) {
			plan.error = "The type of '" + fieldName + "' has no method left to delegate to.";
		}
		return plan;
	}

	public static SourceChange generateDelegates(JavaAnalyzer.Result r, int offset, String fieldName, List<Choice> picked) {
		if(picked == null || picked.isEmpty()) {
			return SourceChange.refused("Select at least one method to delegate to.");
		}
		Generation.Target t = Generation.target(r, offset, "Delegate methods");
		if(t.error != null) {
			return SourceChange.refused(t.error);
		}
		VariableElement fieldElement = null;
		for(VariableTree field : Generation.fields(t)) {
			if(field.getName().contentEquals(fieldName)) {
				Element e = Generation.memberElement(r, t, field);
				if(e instanceof VariableElement) {
					fieldElement = (VariableElement)e;
				}
			}
		}
		if(fieldElement == null || fieldElement.asType().getKind() != javax.lang.model.type.TypeKind.DECLARED) {
			return SourceChange.refused("The field '" + fieldName + "' cannot be delegated to.");
		}
		SourceTypes types = new SourceTypes(r, SourceTypes.enclosingTypes(r, t.path));
		List<String> members = new ArrayList<String>();
		for(Choice choice : picked) {
			members.add(stub(r, types, t.indent, choice.method, fieldElement.asType(), false, "this." + fieldName));
		}
		String text = Generation.insert(r, t, types, members);
		int at = text.indexOf(ClassMembers.withEndings(r.text, members.get(0)));
		int select = at < 0 ? 0 : at + members.get(0).indexOf(picked.get(0).method.getSimpleName().toString() + "(");
		return SourceChange.of(text, select, picked.get(0).method.getSimpleName().toString().length());
	}

	// One stub: @Override when overriding, the substituted signature, and a body that throws or delegates.
	static String stub(JavaAnalyzer.Result r, SourceTypes types, String indent, ExecutableElement m, TypeMirror ownerType, boolean override, String receiver) {
		ExecutableType substituted = null;
		try {
			if(ownerType instanceof DeclaredType) {
				substituted = (ExecutableType)r.types.asMemberOf((DeclaredType)ownerType, m);
			}
		} catch(Exception ex) {
			// keep the declared types
		}
		StringBuilder sb = new StringBuilder();
		if(override) {
			sb.append(indent).append("@Override\n");
		}
		sb.append(indent);
		Set<Modifier> mods = m.getModifiers();
		if(mods.contains(Modifier.PUBLIC)) {
			sb.append("public ");
		} else if(mods.contains(Modifier.PROTECTED)) {
			sb.append("protected ");
		}
		if(!m.getTypeParameters().isEmpty()) {
			sb.append('<');
			boolean first = true;
			for(TypeParameterElement tp : m.getTypeParameters()) {
				if(!first) {
					sb.append(", ");
				}
				first = false;
				sb.append(tp.getSimpleName());
				List<String> bounds = new ArrayList<String>();
				for(TypeMirror bound : tp.getBounds()) {
					String text = types.render(bound);
					if(!text.equals("Object")) {
						bounds.add(text);
					}
				}
				if(!bounds.isEmpty()) {
					sb.append(" extends ").append(String.join(" & ", bounds));
				}
			}
			sb.append(" > ");
		}
		TypeMirror returns = substituted != null ? substituted.getReturnType() : m.getReturnType();
		sb.append(types.render(returns)).append(' ').append(m.getSimpleName()).append('(');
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
				pname = "arg" + index;
			}
			argNames.add(pname);
			TypeMirror ptypeMirror = substituted != null && index < substituted.getParameterTypes().size() ? substituted.getParameterTypes().get(index) : p.asType();
			String ptype;
			if(m.isVarArgs() && index == m.getParameters().size() - 1 && ptypeMirror.getKind() == javax.lang.model.type.TypeKind.ARRAY) {
				ptype = types.render(((ArrayType)ptypeMirror).getComponentType()) + "...";
			} else {
				ptype = types.render(ptypeMirror);
			}
			sb.append(ptype).append(' ').append(pname);
			index++;
		}
		sb.append(')');
		Set<String> thrown = new LinkedHashSet<String>();
		List<? extends TypeMirror> thrownTypes = substituted != null ? substituted.getThrownTypes() : m.getThrownTypes();
		for(TypeMirror th : thrownTypes) {
			thrown.add(types.render(th));
		}
		if(!thrown.isEmpty()) {
			sb.append(" throws ").append(String.join(", ", thrown));
		}
		sb.append(" {\n");
		String call = (receiver == null ? "" : receiver + ".") + m.getSimpleName() + "(" + String.join(", ", argNames) + ")";
		if(receiver != null && returns.getKind() == javax.lang.model.type.TypeKind.VOID) {
			sb.append(indent).append('\t').append(call).append(";\n");
		} else if(receiver != null) {
			sb.append(indent).append("\treturn ").append(call).append(";\n");
		} else {
			sb.append(indent).append("\tthrow new UnsupportedOperationException(\"TODO Auto-generated method stub\");\n");
		}
		sb.append(indent).append('}');
		return sb.toString();
	}
}
