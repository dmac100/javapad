package javapad.lang.transform;


import javapad.lang.CodeMask;
import javapad.lang.JavaAnalyzer;
import javapad.lang.LineEndings;
import javapad.lang.Names;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.type.TypeKind;

// Moving members between types in one file (Pull Up, Push Down, Extract Superclass): slicing a member
// out with its comment, splicing it into another type at another indent, and finding the uses in a moved
// member that would stop meaning the same thing in its new home.
public final class MemberMoves {
	public static class Choice {
		public String label;
		public Tree member;
		public Element element;
		public boolean field;
	}

	// A choice per field/method the type declares itself (constructors and nested types excluded), in source order.
	static List<Choice> choices(JavaAnalyzer.Result r, TreePath typePath) {
		List<Choice> out = new ArrayList<Choice>();
		for(Tree member : ClassMembers.sourceMembers(r, (com.sun.source.tree.ClassTree)typePath.getLeaf())) {
			if(member instanceof VariableTree) {
				VariableTree field = (VariableTree)member;
				Choice choice = new Choice();
				choice.member = member;
				choice.field = true;
				choice.element = ClassMembers.element(r, new TreePath(typePath, member));
				String typeText = field.getType() == null ? "" : r.text.substring(ClassMembers.startOf(r, field.getType()), ClassMembers.endOf(r, field.getType()));
				choice.label = field.getName() + " : " + Names.shorten(typeText);
				out.add(choice);
			} else if(member instanceof MethodTree && !((MethodTree)member).getName().contentEquals("<init>")) {
				MethodTree method = (MethodTree)member;
				Choice choice = new Choice();
				choice.member = member;
				choice.element = ClassMembers.element(r, new TreePath(typePath, member));
				StringBuilder label = new StringBuilder(method.getName().toString()).append('(');
				boolean first = true;
				for(VariableTree param : method.getParameters()) {
					if(!first) {
						label.append(", ");
					}
					first = false;
					label.append(Names.shorten(param.getType() == null ? "?" : param.getType().toString()));
				}
				label.append(')');
				if(method.getReturnType() != null) {
					label.append(" : ").append(Names.shorten(method.getReturnType().toString()));
				}
				choice.label = label.toString();
				out.add(choice);
			}
		}
		return out;
	}

	// The index of the choice whose member text contains the offset, or -1.
	static int choiceAt(JavaAnalyzer.Result r, List<Choice> choices, int offset) {
		for(int i = 0; i < choices.size(); i++) {
			Tree member = choices.get(i).member;
			if(ClassMembers.startOf(r, member) <= offset && offset <= ClassMembers.endOf(r, member)) {
				return i;
			}
		}
		return -1;
	}

	// The member's text with its comment, reindented to the target indent (its own lines keep their shape).
	static String slice(JavaAnalyzer.Result r, Tree member, String targetIndent) {
		String text = r.text;
		int from = ClassMembers.withLeadingComment(text, ClassMembers.startOf(r, member));
		String core = text.substring(from, memberEndForSlice(r, member));
		return MemberSorter.reindent(core, ClassMembers.indentAt(text, from), targetIndent);
	}

	// A field's tree ends before its ';'; a method's includes its body.
	static int memberEndForSlice(JavaAnalyzer.Result r, Tree member) {
		if(member instanceof VariableTree) {
			return ClassMembers.statementEnd(r.text, ClassMembers.startOf(r, member), r.text.length()) + 1;
		}
		return ClassMembers.endOf(r, member);
	}

	// Deleting the member (with its comment) from where it stands, leaving the neighbours' separation intact.
	static Edits.Edit removal(JavaAnalyzer.Result r, Tree member) {
		String text = r.text;
		int from = ClassMembers.withLeadingComment(text, ClassMembers.startOf(r, member));
		int before = from;
		while(before > 0 && Character.isWhitespace(text.charAt(before - 1))) {
			before--;
		}
		return new Edits.Edit(before, memberEndForSlice(r, member), "");
	}

	// An edit appending members at the end of a type's body.
	static Edits.Edit appendEdit(JavaAnalyzer.Result r, TreePath typePath, List<String> slices) {
		com.sun.source.tree.ClassTree type = (com.sun.source.tree.ClassTree)typePath.getLeaf();
		int open = ClassMembers.openBrace(r, type);
		int close = ClassMembers.closeBrace(r, type);
		String text = r.text;
		String nl = LineEndings.of(text);
		StringBuilder joined = new StringBuilder();
		for(int i = 0; i < slices.size(); i++) {
			if(i > 0) {
				joined.append("\n\n");
			}
			joined.append(slices.get(i));
		}
		String added = joined.toString().replace("\n", nl);
		String body = text.substring(open + 1, close);
		if(body.trim().isEmpty()) {
			return new Edits.Edit(open + 1, close, nl + added + nl + ClassMembers.typeIndent(r, type));
		}
		if(body.endsWith("\n") || body.endsWith("\r")) {
			return new Edits.Edit(close, close, nl + added + nl);
		}
		return new Edits.Edit(close, close, nl + nl + added + nl + ClassMembers.typeIndent(r, type));
	}

	// An edit appending a whole new top-level type at the end of the file.
	static Edits.Edit appendTypeEdit(JavaAnalyzer.Result r, String typeText) {
		String text = r.text;
		String nl = LineEndings.of(text);
		String added = typeText.replace("\n", nl);
		if(text.isEmpty() || text.endsWith("\n") || text.endsWith("\r")) {
			return new Edits.Edit(text.length(), text.length(), nl + added + nl);
		}
		return new Edits.Edit(text.length(), text.length(), nl + nl + added + nl);
	}

	// "private" before the member's name becomes "protected" (a member moved to a superclass or out of its class).
	static String widenPrivate(String slice, String memberName) {
		int nameAt = wordIndex(slice, memberName);
		if(nameAt < 0) {
			return slice;
		}
		Matcher m = Pattern.compile("\\bprivate\\b").matcher(slice.substring(0, nameAt));
		if(!m.find()) {
			return slice;
		}
		return slice.substring(0, m.start()) + "protected" + slice.substring(m.end());
	}

	static int wordIndex(String text, String word) {
		int at = text.indexOf(word);
		while(at >= 0) {
			boolean before = at == 0 || !Character.isJavaIdentifierPart(text.charAt(at - 1));
			boolean after = at + word.length() >= text.length() || !Character.isJavaIdentifierPart(text.charAt(at + word.length()));
			if(before && after) {
				return at;
			}
			at = text.indexOf(word, at + 1);
		}
		return -1;
	}

	static boolean isPrivate(Element e) {
		return e != null && e.getModifiers().contains(Modifier.PRIVATE);
	}

	static boolean isAbstract(Element e) {
		return e != null && e.getModifiers().contains(Modifier.ABSTRACT);
	}

	// Erased signature for clash checks, or the field name for a field.
	static String keyOf(JavaAnalyzer.Result r, Choice choice) {
		if(choice.element instanceof ExecutableElement) {
			return ClassMembers.signature((ExecutableElement)choice.element, r);
		}
		return choice.element == null ? choice.label : choice.element.getSimpleName().toString();
	}

	static class Ref {
		Element element;
		boolean bareOrThis;
	}

	// Use of the owner's own fields/methods inside a root subtree, excluding the given elements.
	// bareOrThis marks the uses written without an explicit other receiver (`field`, `this.field()`),
	// which stop resolving when the code moves to another type. Type uses are not reported.
	static List<Ref> referencesTo(JavaAnalyzer.Result r, TreePath root, Element owner, Set<Element> exclude) {
		List<Ref> out = new ArrayList<Ref>();
		java.util.Map<Element, Ref> seen = new java.util.LinkedHashMap<Element, Ref>();
		new TreePathScanner<Void, Void>() {
			void consider(TreePath p, boolean bareOrThis) {
				Element e;
				try {
					e = r.trees.getElement(p);
				} catch(Exception ex) {
					return;
				}
				if(e == null || exclude.contains(e) || !owner.equals(e.getEnclosingElement())) {
					return;
				}
				if(e.getKind() != javax.lang.model.element.ElementKind.FIELD && e.getKind() != javax.lang.model.element.ElementKind.METHOD) {
					return;
				}
				Ref ref = seen.get(e);
				if(ref == null) {
					ref = new Ref();
					ref.element = e;
					ref.bareOrThis = bareOrThis;
					seen.put(e, ref);
					out.add(ref);
				} else if(bareOrThis) {
					ref.bareOrThis = true;
				}
			}

			public Void visitIdentifier(IdentifierTree node, Void p) {
				consider(getCurrentPath(), true);
				return super.visitIdentifier(node, p);
			}

			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				boolean thisReceiver = isThis(node.getExpression());
				consider(getCurrentPath(), thisReceiver);
				return super.visitMemberSelect(node, p);
			}

			boolean isThis(Tree node) {
				if(node instanceof IdentifierTree) {
					return ((IdentifierTree)node).getName().contentEquals("this");
				}
				if(node instanceof MemberSelectTree) {
					// a qualified this: Outer.this
					return ((MemberSelectTree)node).getIdentifier().contentEquals("this");
				}
				return false;
			}
		}.scan(root, null);
		return out;
	}

	static String typeNameOf(JavaAnalyzer.Result r, TreePath typePath) {
		com.sun.source.tree.ClassTree type = (com.sun.source.tree.ClassTree)typePath.getLeaf();
		return type.getSimpleName().toString();
	}

	// The offset just after a type's name and type parameters (where an extends clause goes).
	static int afterTypeName(JavaAnalyzer.Result r, com.sun.source.tree.ClassTree type) {
		String text = r.text;
		String name = type.getSimpleName().toString();
		int at = text.indexOf(name, ClassMembers.startOf(r, type));
		if(at < 0) {
			return ClassMembers.startOf(r, type);
		}
		int nameEnd = at + name.length();
		int pos = nameEnd;
		boolean[] code = CodeMask.flags(text);
		while(pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
			pos++;
		}
		if(pos < text.length() && text.charAt(pos) == '<') {
			int depth = 0;
			while(pos < text.length()) {
				char c = text.charAt(pos);
				if(code[pos]) {
					if(c == '<') {
						depth++;
					} else if(c == '>') {
						depth--;
						if(depth == 0) {
							pos++;
							break;
						}
					}
				}
				pos++;
			}
			return pos;
		}
		// no type parameters: the extends clause goes right after the name, before the existing space
		return nameEnd;
	}

	// The unused-kind guard shared by the member-moving refactorings.
	static String classKindError(com.sun.source.tree.ClassTree type, String what) {
		Tree.Kind kind = type.getKind();
		if(kind == Tree.Kind.CLASS) {
			return null;
		}
		return what + " works on members of a class here, not a " + Generation.kindName(kind) + ".";
	}

	static boolean isObject(javax.lang.model.type.TypeMirror type) {
		return type != null && type.getKind() == javax.lang.model.type.TypeKind.DECLARED
			&& ((javax.lang.model.type.DeclaredType)type).asElement() instanceof javax.lang.model.element.TypeElement
			&& ((javax.lang.model.element.TypeElement)((javax.lang.model.type.DeclaredType)type).asElement()).getQualifiedName().contentEquals("java.lang.Object");
	}

	static boolean noSuperclass(javax.lang.model.element.TypeElement type) {
		return type.getSuperclass() == null || type.getSuperclass().getKind() == javax.lang.model.type.TypeKind.NONE || isObject(type.getSuperclass());
	}
}
