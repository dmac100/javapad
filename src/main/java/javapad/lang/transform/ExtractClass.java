package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.Names;
import javapad.lang.SourceChange;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;

// Refactor > Extract Class: the chosen fields of a class move into a new container class beside it
// (with their own getters and setters there); the class keeps delegating accessors of the same names, so
// every use in this file is rewritten to go through them and nothing else changes meaning. Refused for
// static fields, for a final field with no initializer or with writes, and for an initializer that uses
// the class's own members.
public class ExtractClass {
	public static class Plan {
		public String error;
		public String typeName;
		public String suggestion;
		public final List<String> fields = new ArrayList<String>();
		public final List<String> labels = new ArrayList<String>();
		TreePath typePath;
		TreePath scopePath;
	}

	static class Picked {
		VariableTree tree;
		VariableElement element;
		String name;
		String typeText;
		boolean finalField;
	}

	static class Access {
		int start;
		int end;
		int receiverStart;
		int receiverEnd;
		String receiver;
		TreePath path;
		Picked field;
		int kind; // 0 read, 1 simple write, 2 compound write
		String operator;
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
			plan.error = "Extract Class works on named classes here, not a " + Generation.kindName(type.getKind()) + ".";
			return plan;
		}
		Tree parent = typePath.getParentPath() == null ? null : typePath.getParentPath().getLeaf();
		if(!(parent instanceof ClassTree) && !(parent instanceof com.sun.source.tree.CompilationUnitTree)) {
			plan.error = "Extract Class works on top-level and member types here, not a local class.";
			return plan;
		}
		plan.scopePath = parent instanceof ClassTree ? typePath.getParentPath() : null;
		plan.typePath = typePath;
		plan.typeName = type.getSimpleName().toString();
		for(VariableTree field : ClassMembers.fields(r, type)) {
			if(ClassMembers.isStatic(field)) {
				continue;
			}
			plan.fields.add(field.getName().toString());
			plan.labels.add(field.getName() + " : " + Names.shorten(field.getType() == null ? "?" : field.getType().toString()));
		}
		if(plan.fields.isEmpty()) {
			plan.error = plan.typeName + " has no instance field to extract into a class.";
			return plan;
		}
		plan.suggestion = Character.toUpperCase(plan.fields.get(0).charAt(0)) + plan.fields.get(0).substring(1) + "Details";
		return plan;
	}

	public static SourceChange extract(JavaAnalyzer.Result r, int offset, List<String> pickedNames, String containerName) {
		if(containerName == null || !SourceVersion.isIdentifier(containerName) || SourceVersion.isKeyword(containerName)) {
			return SourceChange.refused("'" + containerName + "' is not a valid class name.");
		}
		Plan plan = plan(r, offset);
		if(plan.error != null) {
			return SourceChange.refused(plan.error);
		}
		if(pickedNames == null || pickedNames.isEmpty()) {
			return SourceChange.refused("Select at least one field to extract.");
		}
		if(nameTaken(r, plan, containerName)) {
			return SourceChange.refused("There is already a type called " + containerName + " beside " + plan.typeName + ".");
		}
		String containerField = Character.toLowerCase(containerName.charAt(0)) + containerName.substring(1);
		ClassTree type = (ClassTree)plan.typePath.getLeaf();
		for(VariableTree field : ClassMembers.fields(r, type)) {
			if(field.getName().contentEquals(containerField)) {
				return SourceChange.refused(plan.typeName + " already has a field called " + containerField + ".");
			}
		}
		List<Picked> picked = new ArrayList<Picked>();
		Map<Element, Picked> byElement = new HashMap<Element, Picked>();
		Element owner = ClassMembers.element(r, plan.typePath);
		for(VariableTree field : ClassMembers.fields(r, type)) {
			if(!pickedNames.contains(field.getName().toString())) {
				continue;
			}
			Picked p = new Picked();
			p.tree = field;
			p.name = field.getName().toString();
			p.element = (VariableElement)ClassMembers.element(r, new TreePath(plan.typePath, field));
			p.finalField = ClassMembers.isFinal(field);
			p.typeText = r.text.substring(ClassMembers.startOf(r, field.getType()), ClassMembers.endOf(r, field.getType()));
			if(p.finalField && field.getInitializer() == null) {
				return SourceChange.refused("The final field " + p.name + " has no initializer to move to the container class.");
			}
			String initError = initializerProblem(r, plan, field, owner);
			if(initError != null) {
				return SourceChange.refused(initError);
			}
			picked.add(p);
			byElement.put(p.element, p);
		}
		if(picked.isEmpty()) {
			return SourceChange.refused("Select at least one field to extract.");
		}
		List<Access> accesses = new ArrayList<Access>();
		String refusal = collect(r, byElement, accesses);
		if(refusal != null) {
			return SourceChange.refused(refusal);
		}
		for(Access access : accesses) {
			if(access.kind != 0 && access.field.finalField) {
				return SourceChange.refused("The final field " + access.field.name + " is assigned to; it cannot be extracted with a setter.");
			}
		}
		String text = r.text;
		String scopeIndent = plan.scopePath == null ? "" : ClassMembers.memberIndent(r, plan.scopePath);
		String containerMemberIndent = scopeIndent + "\t";
		String typeMemberIndent = ClassMembers.memberIndent(r, plan.typePath);
		// the container class: the fields as written, plus plain accessors over them
		List<String> containerMembers = new ArrayList<String>();
		for(Picked p : picked) {
			int from = ClassMembers.startOf(r, p.tree);
			int to = MemberMoves.memberEndForSlice(r, p.tree);
			String slice = MemberSorter.reindent(text.substring(from, to), ClassMembers.indentAt(text, from), containerMemberIndent);
			containerMembers.add(slice);
		}
		for(Picked p : picked) {
			boolean bool = Generation.isBoolean(p.element.asType());
			String getter = GettersAndSetters.getterName(p.name, bool);
			String setter = GettersAndSetters.setterName(p.name);
			containerMembers.add(accessor(containerMemberIndent, p, false, getter, null));
			if(!p.finalField) {
				containerMembers.add(accessor(containerMemberIndent, p, true, setter, null));
			}
		}
		StringBuilder container = new StringBuilder();
		container.append(scopeIndent).append("class ").append(containerName).append(" {\n");
		for(int i = 0; i < containerMembers.size(); i++) {
			if(i > 0) {
				container.append("\n\n");
			}
			container.append(containerMembers.get(i));
		}
		container.append("\n").append(scopeIndent).append('}');
		String containerText = container.toString();
		// the host class: a container field and delegating accessors under the same names
		List<String> hostMembers = new ArrayList<String>();
		hostMembers.add(typeMemberIndent + "private " + containerName + " " + containerField + " = new " + containerName + "();");
		for(Picked p : picked) {
			boolean bool = Generation.isBoolean(p.element.asType());
			String getter = GettersAndSetters.getterName(p.name, bool);
			String setter = GettersAndSetters.setterName(p.name);
			hostMembers.add(accessor(typeMemberIndent, p, false, getter, containerField));
			if(!p.finalField) {
				hostMembers.add(accessor(typeMemberIndent, p, true, setter, containerField));
			}
		}
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		for(Picked p : picked) {
			int[] removal = ClassMembers.declarationRemoval(text, ClassMembers.startOf(r, p.tree));
			edits.add(new Edits.Edit(removal[0], removal[1], ""));
		}
		for(Access access : accesses) {
			boolean contained = false;
			for(Access other : accesses) {
				if(other != access && other.start <= access.start && access.end <= other.end && other.end - other.start > access.end - access.start) {
					contained = true;
					break;
				}
			}
			if(!contained) {
				edits.add(new Edits.Edit(access.start, access.end, replacement(r, accesses, access)));
			}
		}
		edits.add(MemberMoves.appendEdit(r, plan.typePath, hostMembers));
		edits.add(plan.scopePath == null
			? MemberMoves.appendTypeEdit(r, containerText)
			: MemberMoves.appendEdit(r, plan.scopePath, java.util.Arrays.asList(containerText)));
		String result = Edits.apply(text, edits);
		int at = result.indexOf(ClassMembers.withEndings(text, containerText));
		int select = at < 0 ? 0 : at + containerText.indexOf(containerName);
		return SourceChange.of(result, select, containerName.length());
	}

	// A getter (setter=false) or setter over one field; delegating to the container field when given,
	// otherwise over the field itself (inside the container class).
	static String accessor(String indent, Picked p, boolean setter, String methodName, String containerField) {
		StringBuilder sb = new StringBuilder();
		if(setter) {
			sb.append(indent).append("public void ").append(methodName).append('(').append(p.typeText).append(' ').append(p.name).append(") {\n");
			if(containerField == null) {
				sb.append(indent).append("\tthis.").append(p.name).append(" = ").append(p.name).append(";\n");
			} else {
				sb.append(indent).append("\t").append(containerField).append('.').append(methodName).append('(').append(p.name).append(");\n");
			}
		} else {
			sb.append(indent).append("public ").append(p.typeText).append(' ').append(methodName).append("() {\n");
			if(containerField == null) {
				sb.append(indent).append("\treturn this.").append(p.name).append(";\n");
			} else {
				sb.append(indent).append("\treturn ").append(containerField).append('.').append(methodName).append("();\n");
			}
		}
		sb.append(indent).append('}');
		return sb.toString();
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

	static String initializerProblem(JavaAnalyzer.Result r, Plan plan, VariableTree field, Element owner) {
		if(field.getInitializer() == null) {
			return null;
		}
		String[] problem = {null};
		new TreePathScanner<Void, Void>() {
			public Void visitIdentifier(IdentifierTree node, Void p) {
				try {
					Element e = r.trees.getElement(getCurrentPath());
					if(e instanceof VariableElement) {
						if(e.getKind() == javax.lang.model.element.ElementKind.LOCAL_VARIABLE || e.getKind() == javax.lang.model.element.ElementKind.PARAMETER) {
							problem[0] = "The initializer of " + field.getName() + " uses a variable of the method, which the container class cannot see.";
						} else if(e.getKind() == javax.lang.model.element.ElementKind.FIELD && owner != null && owner.equals(e.getEnclosingElement())
							&& !e.getModifiers().contains(Modifier.STATIC)) {
							problem[0] = "The initializer of " + field.getName() + " uses " + e.getSimpleName() + " of " + ((ClassTree)plan.typePath.getLeaf()).getSimpleName() + ", which the container class cannot see.";
						}
					}
				} catch(Exception ex) {
					// not a variable
				}
				return super.visitIdentifier(node, p);
			}
		}.scan(new TreePath(plan.typePath, field.getInitializer()), null);
		return problem[0];
	}

	static String collect(JavaAnalyzer.Result r, Map<Element, Picked> byElement, List<Access> accesses) {
		String[] refusal = {null};
		new TreePathScanner<Void, Void>() {
			void consider(TreePath p, Tree node, int start, int end, String receiver, int receiverStart, int receiverEnd, Picked field) {
				if(refusal[0] != null) {
					return;
				}
				TreePath parentPath = p.getParentPath();
				Tree parent = parentPath == null ? null : parentPath.getLeaf();
				if(parent instanceof UnaryTree) {
					Tree.Kind kind = ((UnaryTree)parent).getKind();
					if(kind == Tree.Kind.PREFIX_INCREMENT || kind == Tree.Kind.PREFIX_DECREMENT || kind == Tree.Kind.POSTFIX_INCREMENT || kind == Tree.Kind.POSTFIX_DECREMENT) {
						refusal[0] = "The field " + field.name + " is updated with ++ or --; change that by hand first.";
						return;
					}
				}
				Access access = new Access();
				access.field = field;
				access.start = start;
				access.end = end;
				access.receiver = receiver;
				access.receiverStart = receiverStart;
				access.receiverEnd = receiverEnd;
				access.path = p;
				if(parent instanceof AssignmentTree && ((AssignmentTree)parent).getVariable() == node) {
					access.kind = 1;
					access.start = ClassMembers.startOf(r, parent);
					access.end = ClassMembers.endOf(r, parent);
					if(!(parentPath.getParentPath() != null && parentPath.getParentPath().getLeaf() instanceof ExpressionStatementTree)) {
						refusal[0] = "An assignment to " + field.name + " is used as a value; rewrite it as a statement first.";
						return;
					}
				} else if(parent instanceof CompoundAssignmentTree && ((CompoundAssignmentTree)parent).getVariable() == node) {
					access.kind = 2;
					access.start = ClassMembers.startOf(r, parent);
					access.end = ClassMembers.endOf(r, parent);
					access.operator = FieldEncapsulator.operator(((CompoundAssignmentTree)parent).getKind());
					if(!(parentPath.getParentPath() != null && parentPath.getParentPath().getLeaf() instanceof ExpressionStatementTree)) {
						refusal[0] = "An assignment to " + field.name + " is used as a value; rewrite it as a statement first.";
						return;
					}
					if(receiver != null && !(((MemberSelectTree)node).getExpression() instanceof IdentifierTree)) {
						refusal[0] = "A compound assignment to " + field.name + " through a call would evaluate the receiver twice.";
						return;
					}
				}
				accesses.add(access);
			}

			public Void visitIdentifier(IdentifierTree node, Void p) {
				try {
					Element e = r.trees.getElement(getCurrentPath());
					Picked field = e == null ? null : byElement.get(e);
					if(field != null && refusal[0] == null) {
						int at = ClassMembers.startOf(r, node);
						consider(getCurrentPath(), node, at, at + node.getName().length(), null, -1, -1, field);
					}
				} catch(Exception ex) {
					// not a field
				}
				return super.visitIdentifier(node, p);
			}

			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				try {
					Element e = r.trees.getElement(getCurrentPath());
					Picked field = e == null ? null : byElement.get(e);
					if(field != null && refusal[0] == null) {
						Tree receiverTree = node.getExpression();
						String receiver = r.text.substring(ClassMembers.startOf(r, receiverTree), ClassMembers.endOf(r, receiverTree));
						consider(getCurrentPath(), node, ClassMembers.startOf(r, node), ClassMembers.endOf(r, node), receiver,
							ClassMembers.startOf(r, receiverTree), ClassMembers.endOf(r, receiverTree), field);
					}
				} catch(Exception ex) {
					// not a field
				}
				return super.visitMemberSelect(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return refusal[0];
	}

	static String expand(JavaAnalyzer.Result r, List<Access> accesses, int from, int to, Access skip) {
		List<Access> inside = new ArrayList<Access>();
		for(Access a : accesses) {
			if(a != skip && a.kind == 0 && a.start >= from && a.end <= to) {
				inside.add(a);
			}
		}
		inside.sort((a, b) -> a.start != b.start ? Integer.compare(a.start, b.start) : Integer.compare(b.end, a.end));
		StringBuilder sb = new StringBuilder();
		int pos = from;
		for(Access a : inside) {
			if(a.start < pos) {
				continue;
			}
			sb.append(r.text, pos, a.start).append(replacement(r, accesses, a));
			pos = a.end;
		}
		sb.append(r.text, pos, to);
		return sb.toString();
	}

	static String replacement(JavaAnalyzer.Result r, List<Access> accesses, Access access) {
		boolean bool = Generation.isBoolean(access.field.element.asType());
		String getter = GettersAndSetters.getterName(access.field.name, bool);
		String setter = GettersAndSetters.setterName(access.field.name);
		String prefix = access.receiver == null ? "" : expand(r, accesses, access.receiverStart, access.receiverEnd, access) + ".";
		Tree parent = access.path.getParentPath().getLeaf();
		if(access.kind == 1) {
			ExpressionTree rhs = ((AssignmentTree)parent).getExpression();
			String rhsText = expand(r, accesses, ClassMembers.startOf(r, rhs), ClassMembers.endOf(r, rhs), access);
			return prefix + setter + "(" + rhsText + ")";
		}
		if(access.kind == 2) {
			ExpressionTree rhs = ((CompoundAssignmentTree)parent).getExpression();
			String rhsText = expand(r, accesses, ClassMembers.startOf(r, rhs), ClassMembers.endOf(r, rhs), access);
			return prefix + setter + "(" + prefix + getter + "() " + access.operator + " (" + rhsText + "))";
		}
		return prefix + getter + "()";
	}
}
