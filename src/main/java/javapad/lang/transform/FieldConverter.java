package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.Navigator;
import javapad.lang.SourceChange;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.util.ElementFilter;

// Refactor > Convert Local Variable to Field: the local's declaration moves to the top of its type
// (static when the method is static); uses keep the name and now mean the field.
public class FieldConverter {
	public static SourceChange convert(JavaAnalyzer.Result r, int offset) {
		Element found = Navigator.elementAt(r, offset);
		if(!(found instanceof VariableElement)) {
			return SourceChange.refused("Put the cursor on a local variable to convert it to a field.");
		}
		VariableElement variable = (VariableElement)found;
		if(variable.getKind() == ElementKind.FIELD) {
			return SourceChange.refused("That is already a field.");
		}
		if(variable.getKind() != ElementKind.LOCAL_VARIABLE) {
			return SourceChange.refused("Only a variable declared in the method can become a field; a parameter cannot.");
		}
		TreePath declPath;
		try {
			declPath = r.trees.getPath(variable);
		} catch(Exception e) {
			declPath = null;
		}
		if(declPath == null || declPath.getCompilationUnit() != r.unit) {
			return SourceChange.refused("The variable is not declared in this file.");
		}
		VariableTree decl = (VariableTree)declPath.getLeaf();
		Tree parent = declPath.getParentPath() == null ? null : declPath.getParentPath().getLeaf();
		if(!(parent instanceof BlockTree)) {
			return SourceChange.refused("The variable is not declared in a block (a for loop or catch parameter, say).");
		}
		String name = decl.getName().toString();
		String text = r.text;
		int declStart = ClassMembers.startOf(r, decl);
		int stmtEnd = ClassMembers.statementEnd(text, declStart, text.length());
		if(ClassMembers.declaresSeveral(text, declStart, stmtEnd + 1)) {
			return SourceChange.refused("The declaration declares several variables; split it first.");
		}
		boolean finalVar = ClassMembers.isFinal(decl);
		if(finalVar && decl.getInitializer() == null) {
			return SourceChange.refused("A final field must be initialized at its declaration, and this variable is assigned in the method.");
		}
		if(decl.getInitializer() != null && usesLocal(r, declPath)) {
			return SourceChange.refused("The initializer uses variables of the method, which a field cannot see.");
		}
		TreePath classPath = Statements.enclosingClass(declPath);
		if(classPath == null) {
			return SourceChange.refused("The variable is not inside a type.");
		}
		ClassTree typeTree = (ClassTree)classPath.getLeaf();
		if(typeTree.getKind() == Tree.Kind.ENUM || typeTree.getKind() == Tree.Kind.INTERFACE || typeTree.getKind() == Tree.Kind.RECORD) {
			return SourceChange.refused("A local variable cannot become a field of a " + Generation.kindName(typeTree.getKind()) + ".");
		}
		Element typeElement = ClassMembers.element(r, classPath);
		if(typeElement instanceof TypeElement) {
			for(VariableElement field : ElementFilter.fieldsIn(r.elements.getAllMembers((TypeElement)typeElement))) {
				if(field.getSimpleName().contentEquals(name)) {
					return SourceChange.refused("The type already has a field '" + name + "' it would clash with.");
				}
			}
		}
		if(captured(r, variable, declPath)) {
			return SourceChange.refused("The variable is captured by a lambda or a nested class.");
		}
		boolean statik = isStaticContext(r, declPath);
		String typeText;
		SourceTypes types = new SourceTypes(r, SourceTypes.enclosingTypes(r, classPath));
		if(decl.getType() == null) {
			return SourceChange.refused("The variable has no written type to declare a field with.");
		}
		String written = text.substring(ClassMembers.startOf(r, decl.getType()), ClassMembers.endOf(r, decl.getType()));
		typeText = written.equals("var") ? types.render(variable.asType()) : written;
		String memberIndent = ClassMembers.memberIndent(r, classPath);
		StringBuilder snippet = new StringBuilder();
		snippet.append(memberIndent).append("private ");
		if(statik) {
			snippet.append("static ");
		}
		if(finalVar) {
			snippet.append("final ");
		}
		snippet.append(typeText).append(' ').append(name);
		if(decl.getInitializer() != null) {
			snippet.append(" = ").append(text.substring(ClassMembers.startOf(r, decl.getInitializer()), ClassMembers.endOf(r, decl.getInitializer())));
		}
		snippet.append(';');
		int[] removal = ClassMembers.declarationRemoval(text, declStart);
		int open = ClassMembers.openBrace(r, typeTree);
		int close = ClassMembers.closeBrace(r, typeTree);
		int deltaOpen = types.importDelta(text, open);
		String imported = types.applyImports(text);
		int removed = removal[1] - removal[0];
		String without = imported.substring(0, removal[0] + types.importDelta(text, removal[0])) + imported.substring(removal[1] + types.importDelta(text, removal[0]));
		String result = ClassMembers.prependMember(without, open + deltaOpen, close + deltaOpen - removed, ClassMembers.typeIndent(r, typeTree), snippet.toString());
		int at = result.indexOf(ClassMembers.withEndings(text, snippet.toString()));
		int select = at < 0 ? open : at + snippet.indexOf(" " + name + (decl.getInitializer() != null ? " =" : ";")) + 1;
		return SourceChange.of(result, select, name.length());
	}

	static boolean usesLocal(JavaAnalyzer.Result r, TreePath declPath) {
		VariableTree decl = (VariableTree)declPath.getLeaf();
		if(decl.getInitializer() == null) {
			return false;
		}
		boolean[] uses = {false};
		new TreePathScanner<Void, Void>() {
			public Void visitIdentifier(IdentifierTree node, Void p) {
				try {
					Element e = r.trees.getElement(getCurrentPath());
					if(e instanceof VariableElement && (((VariableElement)e).getKind() == ElementKind.LOCAL_VARIABLE || ((VariableElement)e).getKind() == ElementKind.PARAMETER)) {
						uses[0] = true;
					}
				} catch(Exception ex) {
					// not a variable
				}
				return super.visitIdentifier(node, p);
			}
		}.scan(new TreePath(declPath, decl.getInitializer()), null);
		return uses[0];
	}

	static boolean captured(JavaAnalyzer.Result r, VariableElement variable, TreePath declPath) {
		Tree block = declPath.getParentPath().getLeaf();
		boolean[] captured = {false};
		new TreePathScanner<Void, Void>() {
			public Void visitIdentifier(IdentifierTree node, Void p) {
				try {
					if(variable.equals(r.trees.getElement(getCurrentPath()))) {
						for(TreePath up = getCurrentPath(); up != null && up.getLeaf() != block; up = up.getParentPath()) {
							if(up.getLeaf() instanceof LambdaExpressionTree || up.getLeaf() instanceof ClassTree) {
								captured[0] = true;
								break;
							}
						}
					}
				} catch(Exception ex) {
					// not this variable
				}
				return super.visitIdentifier(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return captured[0];
	}

	static boolean isStaticContext(JavaAnalyzer.Result r, TreePath declPath) {
		TreePath method = Statements.enclosingMethod(declPath);
		if(method != null) {
			Element e = ClassMembers.element(r, method);
			return e instanceof ExecutableElement && ((ExecutableElement)e).getModifiers().contains(Modifier.STATIC);
		}
		for(TreePath p = declPath; p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof BlockTree && p.getParentPath() != null && p.getParentPath().getLeaf() instanceof ClassTree) {
				return ((BlockTree)p.getLeaf()).isStatic();
			}
		}
		return false;
	}
}
