package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.Navigator;
import javapad.lang.SourceChange;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;

// Refactor > Encapsulate Field: makes the field private, generates its getter (and setter unless final),
// and rewrites the field's uses in this file to go through them. A field of another file is left alone.
public class FieldEncapsulator {
	static class Access {
		int start;
		int end;
		int receiverStart;
		int receiverEnd;
		String receiver;
		TreePath path;
		int kind; // 0 read, 1 simple write, 2 compound write
		String operator;
	}

	public static SourceChange encapsulate(JavaAnalyzer.Result r, int offset) {
		Element found = Navigator.elementAt(r, offset);
		if(found == null || found.getKind() != ElementKind.FIELD) {
			return SourceChange.refused("Put the cursor on a field to encapsulate it.");
		}
		VariableElement field = (VariableElement)found;
		TreePath declPath;
		try {
			declPath = r.trees.getPath(field);
		} catch(Exception e) {
			declPath = null;
		}
		if(declPath == null) {
			return SourceChange.refused("The field is not declared in a source file JavaPad can rewrite.");
		}
		if(declPath.getCompilationUnit() != r.unit) {
			return SourceChange.refused("The field is declared in another file; JavaPad rewrites uses in this file only.");
		}
		if(field.getModifiers().contains(Modifier.STATIC)) {
			return SourceChange.refused("A static field cannot be encapsulated with instance accessors.");
		}
		Element ownerElement = field.getEnclosingElement();
		if(ownerElement != null && (ownerElement.getKind() == ElementKind.INTERFACE || ownerElement.getKind() == ElementKind.ENUM || ownerElement.getKind() == ElementKind.ANNOTATION_TYPE)) {
			return SourceChange.refused("A field of an interface, enum or @interface cannot be encapsulated.");
		}
		VariableTree decl = (VariableTree)declPath.getLeaf();
		TreePath classPath = declPath.getParentPath();
		if(classPath == null || !(classPath.getLeaf() instanceof com.sun.source.tree.ClassTree)) {
			return SourceChange.refused("The field is not a member of a type in this file.");
		}
		String text = r.text;
		String fieldName = field.getSimpleName().toString();
		boolean bool = Generation.isBoolean(field.asType());
		String getter = GettersAndSetters.getterName(fieldName, bool);
		String setter = GettersAndSetters.setterName(fieldName);
		boolean finalField = field.getModifiers().contains(Modifier.FINAL);
		for(MethodTree method : ClassMembers.methods(r, (com.sun.source.tree.ClassTree)classPath.getLeaf())) {
			if(method.getName().contentEquals(getter) && method.getParameters().isEmpty()
				|| method.getName().contentEquals(setter) && method.getParameters().size() == 1) {
				return SourceChange.refused("An accessor for the field already exists; remove it first.");
			}
		}
		int declStart = ClassMembers.startOf(r, decl);
		int stmtEnd = ClassMembers.statementEnd(text, declStart, text.length());
		if(ClassMembers.declaresSeveral(text, declStart, stmtEnd + 1)) {
			return SourceChange.refused("The declaration declares several fields; split it first.");
		}
		if(decl.getType() == null) {
			return SourceChange.refused("The field has no written type.");
		}
		List<Access> accesses = new ArrayList<Access>();
		String refusal = collect(r, field, declPath, accesses);
		if(refusal != null) {
			return SourceChange.refused(refusal);
		}
		if(finalField) {
			for(Access access : accesses) {
				if(access.kind != 0) {
					return SourceChange.refused("The field is final and is assigned to; it cannot gain a setter.");
				}
			}
		}
		String typeText = text.substring(ClassMembers.startOf(r, decl.getType()), ClassMembers.endOf(r, decl.getType()));
		String indent = ClassMembers.memberIndent(r, classPath);
		StringBuilder accessorText = new StringBuilder();
		accessorText.append("\n\n").append(indent).append("public ").append(typeText).append(' ').append(getter).append("() {\n");
		accessorText.append(indent).append("\treturn this.").append(fieldName).append(";\n");
		accessorText.append(indent).append('}');
		if(!finalField) {
			accessorText.append("\n\n").append(indent).append("public void ").append(setter).append('(').append(typeText).append(' ').append(fieldName).append(") {\n");
			accessorText.append(indent).append("\tthis.").append(fieldName).append(" = ").append(fieldName).append(";\n");
			accessorText.append(indent).append('}');
		}
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		for(Access access : accesses) {
			boolean contained = false;
			for(Access other : accesses) {
				if(other != access && other.start <= access.start && access.end <= other.end && other.end - other.start > access.end - access.start) {
					contained = true;
					break;
				}
			}
			if(!contained) {
				edits.add(new Edits.Edit(access.start, access.end, replacement(r, accesses, access, getter, setter)));
			}
		}
		// privatize: replace any visibility word before the type, else put private just before the type
		int typeStart = ClassMembers.startOf(r, decl.getType());
		int typeEnd = ClassMembers.endOf(r, decl.getType());
		String prefix = text.substring(declStart, typeEnd);
		StringBuilder newPrefix = new StringBuilder();
		boolean replaced = false;
		int i = 0;
		while(i < prefix.length()) {
			if(!replaced && Character.isJavaIdentifierStart(prefix.charAt(i))) {
				int j = i;
				while(j < prefix.length() && Character.isJavaIdentifierPart(prefix.charAt(j))) {
					j++;
				}
				String word = prefix.substring(i, j);
				if(word.equals("public") || word.equals("protected") || word.equals("private")) {
					newPrefix.append("private");
					replaced = true;
				} else {
					newPrefix.append(word);
				}
				i = j;
			} else {
				newPrefix.append(prefix.charAt(i));
				i++;
			}
		}
		String privatized = replaced ? newPrefix.toString() : prefix.substring(0, prefix.length() - typeText.length()) + "private " + typeText;
		edits.add(new Edits.Edit(declStart, typeEnd, privatized));
		edits.add(new Edits.Edit(stmtEnd + 1, stmtEnd + 1, ClassMembers.withEndings(text, accessorText.toString())));
		String result = Edits.apply(text, edits);
		int insertAt = Edits.map(edits, stmtEnd + 1);
		String inserted = ClassMembers.withEndings(text, accessorText.toString());
		int select = insertAt + inserted.indexOf(getter + "(");
		return SourceChange.of(result, select, getter.length());
	}

	static String collect(JavaAnalyzer.Result r, VariableElement field, TreePath declPath, List<Access> accesses) {
		String[] refusal = {null};
		new TreePathScanner<Void, Void>() {
			void consider(TreePath p, Tree node, int start, int end, String receiver, int receiverStart, int receiverEnd) {
				if(refusal[0] != null) {
					return;
				}
				TreePath parentPath = p.getParentPath();
				Tree parent = parentPath == null ? null : parentPath.getLeaf();
				if(parent instanceof UnaryTree && (((UnaryTree)parent).getKind() == Tree.Kind.PREFIX_INCREMENT || ((UnaryTree)parent).getKind() == Tree.Kind.PREFIX_DECREMENT
					|| ((UnaryTree)parent).getKind() == Tree.Kind.POSTFIX_INCREMENT || ((UnaryTree)parent).getKind() == Tree.Kind.POSTFIX_DECREMENT)) {
					refusal[0] = "The field is updated with ++ or --; change those by hand first.";
					return;
				}
				Access access = new Access();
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
						refusal[0] = "An assignment to the field is used as a value; rewrite it as a statement first.";
						return;
					}
				} else if(parent instanceof CompoundAssignmentTree && ((CompoundAssignmentTree)parent).getVariable() == node) {
					access.kind = 2;
					access.start = ClassMembers.startOf(r, parent);
					access.end = ClassMembers.endOf(r, parent);
					access.operator = operator(((CompoundAssignmentTree)parent).getKind());
					if(!(parentPath.getParentPath() != null && parentPath.getParentPath().getLeaf() instanceof ExpressionStatementTree)) {
						refusal[0] = "An assignment to the field is used as a value; rewrite it as a statement first.";
						return;
					}
					if(receiver != null && !isSimpleReceiver(((MemberSelectTree)node).getExpression())) {
						refusal[0] = "A compound assignment through a call (such as getCounter().count += 1) would evaluate the receiver twice.";
						return;
					}
				}
				accesses.add(access);
			}

			Element tryElement(TreePath p) {
				try {
					return r.trees.getElement(p);
				} catch(Exception ex) {
					return null;
				}
			}

			boolean isSimpleReceiver(Tree node) {
				// an identifier, which includes a bare this
				return node instanceof IdentifierTree;
			}

			public Void visitIdentifier(IdentifierTree node, Void p) {
				if(refusal[0] == null && field.equals(tryElement(getCurrentPath()))) {
					int at = ClassMembers.startOf(r, node);
					consider(getCurrentPath(), node, at, at + node.getName().length(), null, -1, -1);
				}
				return super.visitIdentifier(node, p);
			}

			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				if(refusal[0] == null && field.equals(tryElement(getCurrentPath()))) {
					Tree receiverTree = node.getExpression();
					int receiverStart = ClassMembers.startOf(r, receiverTree);
					int receiverEnd = ClassMembers.endOf(r, receiverTree);
					String receiver = r.text.substring(receiverStart, receiverEnd);
					consider(getCurrentPath(), node, ClassMembers.startOf(r, node), ClassMembers.endOf(r, node), receiver, receiverStart, receiverEnd);
				}
				return super.visitMemberSelect(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return refusal[0];
	}

	static String operator(Tree.Kind kind) {
		switch(kind) {
			case PLUS_ASSIGNMENT:
				return "+";
			case MINUS_ASSIGNMENT:
				return "-";
			case MULTIPLY_ASSIGNMENT:
				return "*";
			case DIVIDE_ASSIGNMENT:
				return "/";
			case REMAINDER_ASSIGNMENT:
				return "%";
			case XOR_ASSIGNMENT:
				return "^";
			case AND_ASSIGNMENT:
				return "&";
			case OR_ASSIGNMENT:
				return "|";
			case LEFT_SHIFT_ASSIGNMENT:
				return "<<";
			case RIGHT_SHIFT_ASSIGNMENT:
				return ">>";
			case UNSIGNED_RIGHT_SHIFT_ASSIGNMENT:
				return ">>>";
			default:
				return "+";
		}
	}

	// The text of a range with the reads of the field inside it rewritten (used for receivers and right-hand sides).
	static String expand(JavaAnalyzer.Result r, List<Access> accesses, int from, int to, Access skip, String getter, String setter) {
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
			sb.append(r.text, pos, a.start).append(replacement(r, accesses, a, getter, setter));
			pos = a.end;
		}
		sb.append(r.text, pos, to);
		return sb.toString();
	}

	static String replacement(JavaAnalyzer.Result r, List<Access> accesses, Access access, String getter, String setter) {
		String prefix = access.receiver == null ? "" : expand(r, accesses, access.receiverStart, access.receiverEnd, access, getter, setter) + ".";
		TreePath parentPath = access.path.getParentPath();
		Tree parent = parentPath.getLeaf();
		if(access.kind == 1) {
			ExpressionTree rhs = ((AssignmentTree)parent).getExpression();
			String rhsText = expand(r, accesses, ClassMembers.startOf(r, rhs), ClassMembers.endOf(r, rhs), access, getter, setter);
			return prefix + setter + "(" + rhsText + ")";
		}
		if(access.kind == 2) {
			ExpressionTree rhs = ((CompoundAssignmentTree)parent).getExpression();
			String rhsText = expand(r, accesses, ClassMembers.startOf(r, rhs), ClassMembers.endOf(r, rhs), access, getter, setter);
			return prefix + setter + "(" + prefix + getter + "() " + access.operator + " (" + rhsText + "))";
		}
		return prefix + getter + "()";
	}
}
