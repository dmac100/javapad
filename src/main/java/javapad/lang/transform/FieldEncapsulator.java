package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.Navigator;
import javapad.lang.Occurrences;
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
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;

// Refactor > Encapsulate Field: makes the field private, generates its getter (and setter unless final),
// and rewrites the field's uses in every file of the project to go through them.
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

	// What encapsulating a field needs from its declaration: names, positions and the accessor text.
	static class Decl {
		VariableElement field;
		String fieldName;
		String getter;
		String setter;
		String typeText;
		String accessorText;
		boolean finalField;
		int declStart;
		int stmtEnd;
		int typeStart;
		int typeEnd;
	}

	// Validates a field declaration for encapsulation and fills d, or returns why not.
	static String prepare(JavaAnalyzer.Result r, TreePath declPath, Decl d) {
		Element found = ClassMembers.element(r, declPath);
		if(!(found instanceof VariableElement)) {
			return "The field could not be resolved.";
		}
		VariableElement field = (VariableElement)found;
		d.field = field;
		if(field.getModifiers().contains(Modifier.STATIC)) {
			return "A static field cannot be encapsulated with instance accessors.";
		}
		Element ownerElement = field.getEnclosingElement();
		if(ownerElement != null && (ownerElement.getKind() == ElementKind.INTERFACE || ownerElement.getKind() == ElementKind.ENUM || ownerElement.getKind() == ElementKind.ANNOTATION_TYPE)) {
			return "A field of an interface, enum or @interface cannot be encapsulated.";
		}
		VariableTree decl = (VariableTree)declPath.getLeaf();
		TreePath classPath = declPath.getParentPath();
		if(classPath == null || !(classPath.getLeaf() instanceof com.sun.source.tree.ClassTree)) {
			return "The field is not a member of a type in this file.";
		}
		String text = r.text;
		d.fieldName = field.getSimpleName().toString();
		boolean bool = Generation.isBoolean(field.asType());
		d.getter = GettersAndSetters.getterName(d.fieldName, bool);
		d.setter = GettersAndSetters.setterName(d.fieldName);
		d.finalField = field.getModifiers().contains(Modifier.FINAL);
		for(MethodTree method : ClassMembers.methods(r, (com.sun.source.tree.ClassTree)classPath.getLeaf())) {
			if(method.getName().contentEquals(d.getter) && method.getParameters().isEmpty()
				|| method.getName().contentEquals(d.setter) && method.getParameters().size() == 1) {
				return "An accessor for the field already exists; remove it first.";
			}
		}
		d.declStart = ClassMembers.startOf(r, decl);
		d.stmtEnd = ClassMembers.statementEnd(text, d.declStart, text.length());
		if(ClassMembers.declaresSeveral(text, d.declStart, d.stmtEnd + 1)) {
			return "The declaration declares several fields; split it first.";
		}
		if(decl.getType() == null) {
			return "The field has no written type.";
		}
		d.typeText = text.substring(ClassMembers.startOf(r, decl.getType()), ClassMembers.endOf(r, decl.getType()));
		d.typeStart = ClassMembers.startOf(r, decl.getType());
		d.typeEnd = ClassMembers.endOf(r, decl.getType());
		String indent = ClassMembers.memberIndent(r, classPath);
		StringBuilder accessorText = new StringBuilder();
		accessorText.append("\n\n").append(indent).append("public ").append(d.typeText).append(' ').append(d.getter).append("() {\n");
		accessorText.append(indent).append("\treturn this.").append(d.fieldName).append(";\n");
		accessorText.append(indent).append('}');
		if(!d.finalField) {
			accessorText.append("\n\n").append(indent).append("public void ").append(d.setter).append('(').append(d.typeText).append(' ').append(d.fieldName).append(") {\n");
			accessorText.append(indent).append("\tthis.").append(d.fieldName).append(" = ").append(d.fieldName).append(";\n");
			accessorText.append(indent).append('}');
		}
		d.accessorText = accessorText.toString();
		return null;
	}

	// The edits rewriting every access in accesses to go through the accessors (the outermost ones only).
	static List<Edits.Edit> accessEdits(JavaAnalyzer.Result r, List<Access> accesses, String getter, String setter) {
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
		return edits;
	}

	// The edits on the declaration itself: privatize it and append the accessors after it.
	static List<Edits.Edit> declarationEdits(JavaAnalyzer.Result r, Decl d) {
		String text = r.text;
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		String prefix = text.substring(d.declStart, d.typeEnd);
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
		String privatized = replaced ? newPrefix.toString() : prefix.substring(0, prefix.length() - d.typeText.length()) + "private " + d.typeText;
		edits.add(new Edits.Edit(d.declStart, d.typeEnd, privatized));
		edits.add(new Edits.Edit(d.stmtEnd + 1, d.stmtEnd + 1, ClassMembers.withEndings(text, d.accessorText)));
		return edits;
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
		Decl d = new Decl();
		String refusal = prepare(r, declPath, d);
		if(refusal != null) {
			return SourceChange.refused(refusal);
		}
		String text = r.text;
		List<Access> accesses = new ArrayList<Access>();
		refusal = collect(r, field, declPath, accesses);
		if(refusal != null) {
			return SourceChange.refused(refusal);
		}
		if(d.finalField) {
			for(Access access : accesses) {
				if(access.kind != 0) {
					return SourceChange.refused("The field is final and is assigned to; it cannot gain a setter.");
				}
			}
		}
		List<Edits.Edit> edits = accessEdits(r, accesses, d.getter, d.setter);
		edits.addAll(declarationEdits(r, d));
		String result = Edits.apply(text, edits);
		int insertAt = Edits.map(edits, d.stmtEnd + 1);
		String inserted = ClassMembers.withEndings(text, d.accessorText);
		int select = insertAt + inserted.indexOf(d.getter + "(");
		return SourceChange.of(result, select, d.getter.length());
	}

	// Encapsulate Field across the project: the field (wherever the cursor found it) is privatized and
	// given accessors in its declaring file, and every access in every file given is rewritten.
	public static MultiChanges encapsulateAll(JavaAnalyzer analyzer, Map<File, String> contents, File cursor, int offset) {
		String cursorText = contents.get(cursor);
		if(cursorText == null || analyzer == null) {
			return MultiChanges.refused("The file could not be analyzed.");
		}
		JavaAnalyzer.Result cr = analyzer.analyze(cursor, cursorText);
		if(cr == null) {
			return MultiChanges.refused("The file could not be analyzed.");
		}
		Element found = Navigator.elementAt(cr, offset);
		if(found == null || found.getKind() != ElementKind.FIELD) {
			return MultiChanges.refused("Put the cursor on a field to encapsulate it.");
		}
		String key = Occurrences.keyOf(found);
		TreePath cursorDeclPath;
		try {
			cursorDeclPath = cr.trees.getPath(found);
		} catch(Exception e) {
			cursorDeclPath = null;
		}
		if(cursorDeclPath == null) {
			return MultiChanges.refused("The field is not declared in a source file JavaPad can rewrite.");
		}
		File declaring = new File(cursorDeclPath.getCompilationUnit().getSourceFile().toUri());
		File declFile = ClassMembers.findIn(contents, declaring);
		if(declFile == null) {
			return MultiChanges.refused("The field is declared outside the project; JavaPad cannot rewrite it there.");
		}
		JavaAnalyzer.Result dr = declFile.equals(cursor) ? cr : analyzer.analyze(declFile, contents.get(declFile));
		if(dr == null) {
			return MultiChanges.refused("The declaring file could not be analyzed.");
		}
		TreePath declPath = declPathIn(dr, key);
		if(declPath == null) {
			return MultiChanges.refused("The field declaration could not be found in " + declFile.getName() + ".");
		}
		Decl d = new Decl();
		String refusal = prepare(dr, declPath, d);
		if(refusal != null) {
			return MultiChanges.refused(refusal);
		}
		MultiChanges out = new MultiChanges();
		out.focusFile = declFile;
		for(Map.Entry<File, String> entry : contents.entrySet()) {
			JavaAnalyzer.Result fr = entry.getKey().equals(declFile) ? dr : analyzer.analyze(entry.getKey(), entry.getValue());
			if(fr == null) {
				return MultiChanges.refused("Could not analyze " + entry.getKey().getName() + ".");
			}
			List<Access> accesses = new ArrayList<Access>();
			refusal = collect(fr, e -> e != null && key.equals(Occurrences.keyOf(e)), accesses);
			if(refusal != null) {
				return MultiChanges.refused(entry.getKey().getName() + ": " + refusal);
			}
			if(d.finalField) {
				for(Access access : accesses) {
					if(access.kind != 0) {
						return MultiChanges.refused("The field is final and is assigned to; it cannot gain a setter.");
					}
				}
			}
			List<Edits.Edit> edits = accessEdits(fr, accesses, d.getter, d.setter);
			if(entry.getKey().equals(declFile)) {
				edits.addAll(declarationEdits(dr, d));
				String inserted = ClassMembers.withEndings(fr.text, d.accessorText);
				out.selectStart = Edits.map(edits, d.stmtEnd + 1) + Math.max(0, inserted.indexOf(d.getter + "("));
				out.selectLength = d.getter.length();
			}
			if(!edits.isEmpty()) {
				out.texts.put(entry.getKey(), Edits.apply(entry.getValue(), edits));
			}
		}
		return out;
	}

	// The declaration path of the field member with the given key in this file, or null.
	static TreePath declPathIn(JavaAnalyzer.Result r, String key) {
		TreePath[] found = {null};
		new TreePathScanner<Void, Void>() {
			public Void visitVariable(VariableTree node, Void p) {
				if(found[0] == null && getCurrentPath().getParentPath() != null
					&& getCurrentPath().getParentPath().getLeaf() instanceof com.sun.source.tree.ClassTree
					&& key.equals(Occurrences.keyOf(ClassMembers.element(r, getCurrentPath())))) {
					found[0] = getCurrentPath();
				}
				return super.visitVariable(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return found[0];
	}

	static String collect(JavaAnalyzer.Result r, VariableElement field, TreePath declPath, List<Access> accesses) {
		return collect(r, e -> field.equals(e), accesses);
	}

	// The same, matching accesses by a test on their element (a qualified-name key, for files analyzed separately).
	static String collect(JavaAnalyzer.Result r, Predicate<Element> same, List<Access> accesses) {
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
				if(refusal[0] == null && same.test(tryElement(getCurrentPath()))) {
					int at = ClassMembers.startOf(r, node);
					consider(getCurrentPath(), node, at, at + node.getName().length(), null, -1, -1);
				}
				return super.visitIdentifier(node, p);
			}

			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				if(refusal[0] == null && same.test(tryElement(getCurrentPath()))) {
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
