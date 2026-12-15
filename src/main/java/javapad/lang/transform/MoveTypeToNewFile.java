package javapad.lang.transform;


import javapad.lang.CodeMask;
import javapad.lang.ImportEditor;
import javapad.lang.JavaAnalyzer;
import javapad.lang.LineEndings;
import javapad.lang.Occurrences;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;

// Refactor > Move Type to New File: a secondary top-level type, or a member type, becomes a top-level
// type in a new file beside this one (same package, same imports). Qualified uses of a moved member type
// in this file are rewritten to its simple name. Refused where the type uses its enclosing type's
// instance (Outer.this, or an enclosing member without a receiver), which a top-level type cannot do.
// Uses in other files are rewritten by rewriteUses, once the plan is known.
public class MoveTypeToNewFile {
	public static class Plan {
		public String error;
		public String typeName;
		public String fileName;
		public String newContent;
		public String modifiedText;
		// the moved type's qualified name, its cross-file key and its (new top-level) package
		public String qualified;
		public String key;
		public String packageName;
	}

	private static final Pattern IMPORT_STATEMENT = Pattern.compile("(?m)(?:^|(?<=;))[ \\t\\f]*import[ \\t\\f]+(static[ \\t\\f]+)?([\\w$.]+(?:\\.\\*)?)[ \\t\\f]*;(?:[ \\t\\f]*(?://[^\\r\\n]*)?(?:\\r\\n|\\r|\\n))?");

	public static Plan plan(JavaAnalyzer.Result r, int offset) {
		Plan plan = new Plan();
		String text = r.text;
		TreePath typePath = ClassMembers.typeAt(r, offset);
		if(typePath == null) {
			plan.error = "Put the cursor inside a type to move.";
			return plan;
		}
		ClassTree type = (ClassTree)typePath.getLeaf();
		String typeName = type.getSimpleName().toString();
		if(typeName.isEmpty()) {
			plan.error = "An anonymous class cannot move to a new file.";
			return plan;
		}
		Element found = ClassMembers.element(r, typePath);
		if(!(found instanceof TypeElement)) {
			plan.error = "Put the cursor inside a type to move.";
			return plan;
		}
		Tree parent = typePath.getParentPath() == null ? null : typePath.getParentPath().getLeaf();
		boolean topLevel = parent instanceof CompilationUnitTree;
		boolean member = parent instanceof ClassTree;
		if(!topLevel && !member) {
			plan.error = "A local type cannot move to a new file.";
			return plan;
		}
		CompilationUnitTree unit = r.unit;
		String fileBase = new File(unit.getSourceFile().getName()).getName();
		if(fileBase.endsWith(".java")) {
			fileBase = fileBase.substring(0, fileBase.length() - 5);
		}
		if(topLevel && typeName.equals(fileBase)) {
			plan.error = typeName + " is already in its own file.";
			return plan;
		}
		int sliceStart = ClassMembers.withLeadingComment(text, ClassMembers.startOf(r, type));
		int sliceEnd = ClassMembers.endOf(r, type);
		if(member) {
			String refusal = outerUse(r, typePath, (TypeElement)found);
			if(refusal != null) {
				plan.error = refusal;
				return plan;
			}
		}
		// qualified uses of the type itself (Outer.Inner) become the simple name in both texts
		List<int[]> qualified = new ArrayList<int[]>();
		collectQualified(r, (TypeElement)found, qualified);
		String slice = text.substring(sliceStart, sliceEnd);
		for(int i = qualified.size() - 1; i >= 0; i--) {
			int[] range = qualified.get(i);
			if(range[0] >= sliceStart && range[1] <= sliceEnd) {
				slice = slice.substring(0, range[0] - sliceStart) + typeName + slice.substring(range[1] - sliceStart);
			}
		}
		String dedented = MemberSorter.reindent(slice, ClassMembers.indentAt(text, sliceStart), "");
		if(member) {
			// a member type's static no longer applies at top level
			Matcher kind = Pattern.compile("\\b(class|interface|enum|record)\\b").matcher(dedented);
			if(kind.find()) {
				dedented = dedented.substring(0, kind.start()).replaceAll("\\bstatic\\s+", "") + dedented.substring(kind.start());
			}
		}
		String nl = LineEndings.of(text);
		StringBuilder content = new StringBuilder();
		if(unit.getPackageName() != null) {
			content.append("package ").append(text.substring(ClassMembers.startOf(r, unit.getPackageName()), ClassMembers.endOf(r, unit.getPackageName()))).append(';').append(nl);
		}
		StringBuilder importBlock = new StringBuilder();
		for(Tree imp : unit.getImports()) {
			importBlock.append(text, ClassMembers.startOf(r, imp), ClassMembers.endOf(r, imp)).append(nl);
		}
		if(importBlock.length() > 0) {
			if(content.length() > 0) {
				content.append(nl);
			}
			content.append(importBlock);
		}
		if(content.length() > 0) {
			content.append(nl);
		}
		content.append(dedented);
		if(!content.toString().endsWith("\n") && !content.toString().endsWith("\r")) {
			content.append(nl);
		}
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		int before = sliceStart;
		while(before > 0 && Character.isWhitespace(text.charAt(before - 1))) {
			before--;
		}
		edits.add(new Edits.Edit(before, sliceEnd, ""));
		for(int[] range : qualified) {
			if(range[0] >= sliceStart && range[1] <= sliceEnd) {
				continue; // inside the moved slice: rewritten in the new file instead
			}
			edits.add(new Edits.Edit(range[0], range[1], typeName));
		}
		plan.modifiedText = Edits.apply(text, edits);
		plan.newContent = content.toString();
		plan.typeName = typeName;
		plan.fileName = typeName + ".java";
		plan.qualified = ((TypeElement)found).getQualifiedName().toString();
		plan.key = Occurrences.keyOf(found);
		plan.packageName = ImportEditor.packageOf(text);
		return plan;
	}

	// The changes to the other files: qualified uses of the moved type (Outer.Inner) become its new
	// name (the simple name in its own package, the fully qualified name elsewhere), and an import of
	// the old qualified name follows it. Plain uses through an import keep working as they are.
	public static MultiChanges rewriteUses(JavaAnalyzer analyzer, Map<File, String> contents, File source, Plan plan) {
		MultiChanges out = new MultiChanges();
		out.focusFile = source;
		if(plan.error != null || plan.key == null) {
			out.error = plan.error;
			return out;
		}
		String newFqn = plan.packageName.isEmpty() ? plan.typeName : plan.packageName + "." + plan.typeName;
		for(Map.Entry<File, String> entry : contents.entrySet()) {
			if(ClassMembers.canonical(entry.getKey()).equals(ClassMembers.canonical(source))) {
				continue;
			}
			String text = entry.getValue();
			JavaAnalyzer.Result r = analyzer.analyze(entry.getKey(), text);
			if(r == null) {
				continue;
			}
			boolean samePackage = ImportEditor.packageOf(text).equals(plan.packageName);
			String replacement = samePackage ? plan.typeName : newFqn;
			List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
			List<int[]> qualified = new ArrayList<int[]>();
			collectQualifiedByKey(r, plan.key, qualified);
			for(int[] range : qualified) {
				edits.add(new Edits.Edit(range[0], range[1], replacement));
			}
			boolean[] code = CodeMask.flags(text);
			Matcher m = IMPORT_STATEMENT.matcher(text);
			while(m.find()) {
				int at = text.indexOf("import", m.start());
				if(at < 0 || at >= code.length || !code[at]) {
					continue;
				}
				boolean statics = m.group(1) != null;
				String imp = m.group(2);
				if(!statics && imp.equals(plan.qualified)) {
					if(samePackage) {
						edits.add(new Edits.Edit(m.start(), m.end(), ""));
					} else {
						edits.add(new Edits.Edit(m.start(2), m.end(2), newFqn));
					}
				} else if(statics && imp.startsWith(plan.qualified + ".")) {
					edits.add(new Edits.Edit(m.start(2), m.start(2) + plan.qualified.length(), newFqn));
				}
			}
			if(!edits.isEmpty()) {
				out.texts.put(entry.getKey(), Edits.apply(text, edits));
			}
		}
		return out;
	}

	static void collectQualifiedByKey(JavaAnalyzer.Result r, String key, List<int[]> out) {
		new TreePathScanner<Void, Void>() {
			// an import's qualified name is a MemberSelect too, but imports are rewritten separately below
			public Void visitImport(com.sun.source.tree.ImportTree node, Void p) {
				return null;
			}

			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				try {
					Element e = r.trees.getElement(getCurrentPath());
					if(e != null && key.equals(Occurrences.keyOf(e))) {
						out.add(new int[] {ClassMembers.startOf(r, node), ClassMembers.endOf(r, node)});
					}
				} catch(Exception ex) {
					// unresolved name
				}
				return super.visitMemberSelect(node, p);
			}
		}.scan(new TreePath(r.unit), null);
	}

	// Why the nested type cannot stand alone at top level, or null.
	static String outerUse(JavaAnalyzer.Result r, TreePath typePath, TypeElement moved) {
		TreePath outerPath = typePath.getParentPath();
		Element outerFound = ClassMembers.element(r, outerPath);
		if(!(outerFound instanceof TypeElement)) {
			return null;
		}
		TypeElement outer = (TypeElement)outerFound;
		String[] refusal = {null};
		new TreePathScanner<Void, Void>() {
			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				if(node.getIdentifier().contentEquals("this")) {
					refusal[0] = "The type uses " + outer.getSimpleName() + ".this, which a top-level type cannot say.";
					return super.visitMemberSelect(node, p);
				}
				return super.visitMemberSelect(node, p);
			}
		}.scan(typePath, null);
		if(refusal[0] != null) {
			return refusal[0];
		}
		Set<Element> none = new HashSet<Element>();
		none.add(moved);
		for(MemberMoves.Ref ref : MemberMoves.referencesTo(r, typePath, outer, none)) {
			if(ref.bareOrThis) {
				return "The type uses " + ref.element.getSimpleName() + " of " + outer.getSimpleName() + " without naming it; a top-level type cannot see it.";
			}
		}
		return null;
	}

	// Ranges of Outer.Inner style uses of the type (the whole qualified name), in source order.
	static void collectQualified(JavaAnalyzer.Result r, TypeElement moved, List<int[]> out) {
		new TreePathScanner<Void, Void>() {
			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				try {
					Element e = r.trees.getElement(getCurrentPath());
					if(moved.equals(e)) {
						out.add(new int[] {ClassMembers.startOf(r, node), ClassMembers.endOf(r, node)});
					}
				} catch(Exception ex) {
					// unresolved name
				}
				return super.visitMemberSelect(node, p);
			}
		}.scan(new TreePath(r.unit), null);
	}
}
