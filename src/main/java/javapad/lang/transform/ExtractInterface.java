package javapad.lang.transform;


import javapad.lang.CodeMask;
import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;

// Refactor > Extract Interface: creates a new interface (in this file, beside the type) with the chosen
// methods of the type at the cursor as abstract methods (chosen constant fields as constants), and makes
// the type implement it. The methods stay in the type. Type parameters of the type itself cannot be used
// by the interface, so members mentioning them are refused.
public class ExtractInterface {
	public static class Plan {
		public String error;
		public String typeName;
		public String suggestion;
		public final List<MemberMoves.Choice> choices = new ArrayList<MemberMoves.Choice>();
		public int caretChoice = -1;
		TreePath typePath;
		TreePath scopePath;
	}

	public static Plan plan(JavaAnalyzer.Result r, int offset) {
		Plan plan = new Plan();
		TreePath typePath = ClassMembers.typeAt(r, offset);
		if(typePath == null) {
			plan.error = "Put the cursor inside a class first.";
			return plan;
		}
		ClassTree type = (ClassTree)typePath.getLeaf();
		if(type.getKind() != Tree.Kind.CLASS || type.getSimpleName().length() == 0) {
			plan.error = "Extract Interface works on named classes here, not a " + Generation.kindName(type.getKind()) + ".";
			return plan;
		}
		Tree parent = typePath.getParentPath() == null ? null : typePath.getParentPath().getLeaf();
		if(!(parent instanceof ClassTree) && !(parent instanceof com.sun.source.tree.CompilationUnitTree)) {
			plan.error = "Extract Interface works on top-level and member types here, not a local class.";
			return plan;
		}
		plan.scopePath = parent instanceof ClassTree ? typePath.getParentPath() : null;
		plan.typePath = typePath;
		plan.typeName = type.getSimpleName().toString();
		plan.suggestion = plan.typeName.length() > 1 && plan.typeName.startsWith("I") && Character.isUpperCase(plan.typeName.charAt(1))
			? plan.typeName.substring(1) : plan.typeName + "Interface";
		for(MemberMoves.Choice choice : MemberMoves.choices(r, typePath)) {
			if(choice.field) {
				Element e = choice.element;
				if(e instanceof VariableElement && e.getModifiers().contains(Modifier.STATIC) && e.getModifiers().contains(Modifier.FINAL)
					&& ((VariableElement)e).getConstantValue() != null) {
					plan.choices.add(choice);
				}
			} else if(choice.element != null && !choice.element.getModifiers().contains(Modifier.STATIC)) {
				plan.choices.add(choice);
			}
		}
		plan.caretChoice = MemberMoves.choiceAt(r, plan.choices, offset);
		if(plan.choices.isEmpty()) {
			plan.error = plan.typeName + " has no method (or constant field) to put in an interface.";
		}
		return plan;
	}

	public static SourceChange extract(JavaAnalyzer.Result r, int offset, List<String> pickedLabels, String interfaceName) {
		if(interfaceName == null || !SourceVersion.isIdentifier(interfaceName) || SourceVersion.isKeyword(interfaceName)) {
			return SourceChange.refused("'" + interfaceName + "' is not a valid interface name.");
		}
		Plan plan = plan(r, offset);
		if(plan.error != null) {
			return SourceChange.refused(plan.error);
		}
		if(pickedLabels == null || pickedLabels.isEmpty()) {
			return SourceChange.refused("Select at least one method for the interface.");
		}
		if(nameTaken(r, plan, interfaceName)) {
			return SourceChange.refused("There is already a type called " + interfaceName + " beside " + plan.typeName + ".");
		}
		Element owner = ClassMembers.element(r, plan.typePath);
		List<MemberMoves.Choice> picked = new ArrayList<MemberMoves.Choice>();
		for(MemberMoves.Choice choice : plan.choices) {
			if(pickedLabels.contains(choice.label)) {
				picked.add(choice);
			}
		}
		if(picked.isEmpty()) {
			return SourceChange.refused("Select at least one method for the interface.");
		}
		String scopeIndent = plan.scopePath == null ? "" : ClassMembers.memberIndent(r, plan.scopePath);
		String memberIndent = scopeIndent + "\t";
		List<String> sigs = new ArrayList<String>();
		List<Edits.Edit> widenings = new ArrayList<Edits.Edit>();
		for(MemberMoves.Choice choice : picked) {
			if(choice.field) {
				sigs.add(MemberMoves.slice(r, choice.member, memberIndent));
			} else {
				String sig = signature(r, plan, (MethodTree)choice.member, memberIndent, owner);
				if(sig == null) {
					return SourceChange.refused(choice.label + " uses a type parameter of " + plan.typeName + ", which the new interface cannot see.");
				}
				sigs.add(sig);
				// the interface method is public, so the implementing method in the class must become public too
				Edits.Edit widen = widen(r, (MethodTree)choice.member);
				if(widen != null) {
					widenings.add(widen);
				}
			}
		}
		StringBuilder decl = new StringBuilder();
		decl.append(scopeIndent).append("interface ").append(interfaceName).append(" {\n");
		for(int i = 0; i < sigs.size(); i++) {
			if(i > 0) {
				decl.append("\n\n");
			}
			decl.append(sigs.get(i));
		}
		decl.append("\n").append(scopeIndent).append('}');
		String typeText = decl.toString();
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>(widenings);
		edits.add(plan.scopePath == null ? MemberMoves.appendTypeEdit(r, typeText) : MemberMoves.appendEdit(r, plan.scopePath, java.util.Arrays.asList(typeText)));
		// the type implements the new interface, appended to its implements clause (or a new one before the body)
		ClassTree type = (ClassTree)plan.typePath.getLeaf();
		int open = ClassMembers.openBrace(r, type);
		int before = open;
		while(before > 0 && Character.isWhitespace(r.text.charAt(before - 1))) {
			before--;
		}
		String header = r.text.substring(ClassMembers.startOf(r, type), before);
		String added = implementsClause(header) ? ", " + interfaceName : " implements " + interfaceName;
		edits.add(new Edits.Edit(before, before, added));
		String result = Edits.apply(r.text, edits);
		int at = result.indexOf(ClassMembers.withEndings(r.text, typeText));
		int select = at < 0 ? 0 : at + typeText.indexOf(interfaceName);
		return SourceChange.of(result, select, interfaceName.length());
	}

	// Makes a method public: replaces its visibility word, or inserts one before the return type.
	static Edits.Edit widen(JavaAnalyzer.Result r, MethodTree method) {
		int from = ClassMembers.startOf(r, method);
		int to = ClassMembers.startOf(r, method.getReturnType());
		String segment = r.text.substring(from, to);
		boolean[] code = CodeMask.flags(r.text);
		Matcher m = Pattern.compile("\\b(private|protected|public)\\b").matcher(segment);
		while(m.find()) {
			if(!code[from + m.start()]) {
				continue;
			}
			return m.group().equals("public") ? null : new Edits.Edit(from + m.start(), from + m.end(), "public");
		}
		return new Edits.Edit(to, to, "public ");
	}

	static boolean implementsClause(String header) {
		boolean[] code = CodeMask.flags(header);
		StringBuilder masked = new StringBuilder();
		for(int i = 0; i < header.length(); i++) {
			masked.append(code[i] ? header.charAt(i) : ' ');
		}
		return masked.toString().matches("(?s).*\\bimplements\\b.*");
	}

	static boolean nameTaken(JavaAnalyzer.Result r, Plan plan, String name) {
		if(plan.scopePath != null) {
			for(Tree member : ClassMembers.sourceMembers(r, (ClassTree)plan.scopePath.getLeaf())) {
				if(member instanceof ClassTree && ((ClassTree)member).getSimpleName().contentEquals(name)) {
					return true;
				}
			}
			return false;
		}
		for(Tree decl : r.unit.getTypeDecls()) {
			if(decl instanceof ClassTree && ((ClassTree)decl).getSimpleName().contentEquals(name)) {
				return true;
			}
		}
		return false;
	}

	// "public Ret name(params) throws X;" from the method as written, or null when it uses the type's type parameters.
	static String signature(JavaAnalyzer.Result r, Plan plan, MethodTree method, String indent, Element owner) {
		if(owner instanceof TypeElement && ExtractSuperclass.usesTypeParameters(r, choiceOf(method, plan), (TypeElement)owner)) {
			return null;
		}
		String text = r.text;
		StringBuilder sb = new StringBuilder();
		sb.append(indent).append("public ");
		if(!method.getTypeParameters().isEmpty()) {
			int from = ClassMembers.startOf(r, method.getTypeParameters().get(0));
			int to = ClassMembers.endOf(r, method.getTypeParameters().get(method.getTypeParameters().size() - 1));
			sb.append('<').append(text.substring(from, to)).append("> ");
		}
		sb.append(text.substring(ClassMembers.startOf(r, method.getReturnType()), ClassMembers.endOf(r, method.getReturnType())));
		sb.append(' ').append(method.getName()).append('(');
		ExecutableElement element = null;
		for(MemberMoves.Choice choice : plan.choices) {
			if(choice.member == method && choice.element instanceof ExecutableElement) {
				element = (ExecutableElement)choice.element;
			}
		}
		boolean first = true;
		int index = 0;
		for(VariableTree param : method.getParameters()) {
			if(!first) {
				sb.append(", ");
			}
			first = false;
			String typeText = text.substring(ClassMembers.startOf(r, param.getType()), ClassMembers.endOf(r, param.getType()));
			if(element != null && element.isVarArgs() && index == method.getParameters().size() - 1 && typeText.endsWith("[]")) {
				typeText = typeText.substring(0, typeText.length() - 2) + "...";
			}
			sb.append(typeText).append(' ').append(param.getName());
			index++;
		}
		sb.append(')');
		if(!method.getThrows().isEmpty()) {
			sb.append(" throws ");
			boolean firstThrown = true;
			for(Tree thrown : method.getThrows()) {
				if(!firstThrown) {
					sb.append(", ");
				}
				firstThrown = false;
				sb.append(text.substring(ClassMembers.startOf(r, thrown), ClassMembers.endOf(r, thrown)));
			}
		}
		sb.append(';');
		return sb.toString();
	}

	static MemberMoves.Choice choiceOf(MethodTree method, Plan plan) {
		for(MemberMoves.Choice choice : plan.choices) {
			if(choice.member == method) {
				return choice;
			}
		}
		return null;
	}
}
