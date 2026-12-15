package javapad.lang;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeParameterTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePathScanner;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;

// The other places where the identifier at a position refers to the same thing: the same local variable, field, method or class,
// not just the same letters. Falls back to matching whole words in code when javac cannot resolve the identifier.
public class Occurrences {
	// Ranges {start, end} (end exclusive) of every use of the identifier text[offset, offset + length), in order.
	public static List<int[]> find(JavaAnalyzer analyzer, File file, String text, int offset, int length) {
		String name = text.substring(offset, offset + length);
		JavaAnalyzer.Result r = analyzer == null ? null : analyzer.analyze(file, text);
		if(r != null) {
			List<int[]> found = semantic(r, name, offset, length);
			if(found != null) {
				return found;
			}
		}
		return textual(text, name);
	}

	// null if the identifier does not resolve to a declaration
	public static List<int[]> semantic(JavaAnalyzer.Result r, String name, int offset, int length) {
		Element target = Navigator.elementAt(r, offset);
		if(target == null && length > 1) {
			target = Navigator.elementAt(r, offset + 1);
		}
		if(target == null) {
			return null;
		}
		Element wanted = canonical(target);
		if(wanted.getKind() == ElementKind.OTHER || wanted.asType().getKind() == TypeKind.ERROR) {
			// javac makes up a new error symbol for every use of a name it cannot find
			return null;
		}
		if(!wanted.getSimpleName().contentEquals(name)) {
			// the selection is not this element's name (an unresolved name inside a method, say), so match the words instead
			return null;
		}
		return scan(r, name, e -> canonical(e).equals(wanted));
	}

	// The occurrences in this file of the element with the given key (see keyOf), for a declaration
	// or use identified in another file's analysis: elements from separate analyses are not equal,
	// so cross-file matching compares keys. Empty when this file does not mention it.
	public static List<int[]> semantic(JavaAnalyzer.Result r, String name, String key) {
		if(key == null) {
			return null;
		}
		return scan(r, name, e -> key.equals(keyOf(e)));
	}

	// A string identity for an element that survives across separate analyses: the enclosing type's
	// qualified name and the simple name, with erased-ish parameter types for a method. A constructor
	// stands for its class, as in canonical.
	public static String keyOf(Element e) {
		if(e == null) {
			return null;
		}
		Element c = canonical(e);
		Element enc = c.getEnclosingElement();
		String owner;
		if(enc == null) {
			owner = "";
		} else if(enc instanceof TypeElement) {
			owner = ((TypeElement)enc).getQualifiedName().toString();
		} else if(enc instanceof PackageElement) {
			owner = ((PackageElement)enc).getQualifiedName().toString();
		} else {
			owner = keyOf(enc);
		}
		StringBuilder sb = new StringBuilder(owner).append('#').append(c.getSimpleName());
		if(c instanceof ExecutableElement) {
			sb.append('(');
			boolean first = true;
			for(VariableElement p : ((ExecutableElement)c).getParameters()) {
				if(!first) {
					sb.append(',');
				}
				first = false;
				sb.append(p.asType().toString());
			}
			sb.append(')');
		}
		return sb.toString();
	}

	static List<int[]> scan(JavaAnalyzer.Result r, String name, Predicate<Element> same) {
		TreeMap<Integer, int[]> found = new TreeMap<Integer, int[]>();
		SourcePositions sp = r.trees.getSourcePositions();
		String text = r.text;
		new TreePathScanner<Void, Void>() {
			boolean matches() {
				try {
					Element e = r.trees.getElement(getCurrentPath());
					return e != null && same.test(canonical(e));
				} catch(Exception ex) {
					return false;
				}
			}

			void add(int start) {
				if(start >= 0 && start + name.length() <= text.length() && text.startsWith(name, start)) {
					found.put(start, new int[] {start, start + name.length()});
				}
			}

			// the name of a declaration: the first whole word equal to it at or after a position
			void addWordFrom(long from) {
				if(from < 0) {
					return;
				}
				int i = text.indexOf(name, (int)from);
				while(i >= 0) {
					boolean before = i == 0 || !Character.isJavaIdentifierPart(text.charAt(i - 1));
					boolean after = i + name.length() >= text.length() || !Character.isJavaIdentifierPart(text.charAt(i + name.length()));
					if(before && after) {
						add(i);
						return;
					}
					i = text.indexOf(name, i + 1);
				}
			}

			public Void visitIdentifier(IdentifierTree n, Void p) {
				if(n.getName().contentEquals(name) && matches()) {
					add((int)sp.getStartPosition(r.unit, n));
				}
				return super.visitIdentifier(n, p);
			}

			public Void visitMemberSelect(MemberSelectTree n, Void p) {
				if(n.getIdentifier().contentEquals(name) && matches()) {
					add((int)sp.getEndPosition(r.unit, n) - name.length());
				}
				return super.visitMemberSelect(n, p);
			}

			public Void visitMemberReference(MemberReferenceTree n, Void p) {
				if(n.getName().contentEquals(name) && matches()) {
					add((int)sp.getEndPosition(r.unit, n) - name.length());
				}
				return super.visitMemberReference(n, p);
			}

			public Void visitVariable(VariableTree n, Void p) {
				if(n.getName().contentEquals(name) && matches()) {
					Tree type = n.getType();
					long from = type == null ? -1 : sp.getEndPosition(r.unit, type);
					addWordFrom(from >= 0 ? from : sp.getStartPosition(r.unit, n));
				}
				return super.visitVariable(n, p);
			}

			public Void visitMethod(MethodTree n, Void p) {
				String methodName = n.getName().contentEquals("<init>") ? name : n.getName().toString();
				if(methodName.equals(name) && matches()) {
					Tree type = n.getReturnType();
					long from = type == null ? -1 : sp.getEndPosition(r.unit, type);
					// a constructor that javac added itself has no text of its own
					if(!(type == null && sp.getStartPosition(r.unit, n) == sp.getEndPosition(r.unit, n))) {
						addWordFrom(from >= 0 ? from : sp.getStartPosition(r.unit, n));
					}
				}
				return super.visitMethod(n, p);
			}

			public Void visitClass(ClassTree n, Void p) {
				if(n.getSimpleName().contentEquals(name) && matches()) {
					long start = sp.getStartPosition(r.unit, n);
					if(start >= 0) {
						Matcher m = Pattern.compile("\\b(?:class|interface|enum|record)\\s+(" + Pattern.quote(name) + ")\\b").matcher(text);
						if(m.find((int)start)) {
							add(m.start(1));
						}
					}
				}
				return super.visitClass(n, p);
			}

			public Void visitTypeParameter(TypeParameterTree n, Void p) {
				if(n.getName().contentEquals(name) && matches()) {
					add((int)sp.getStartPosition(r.unit, n));
				}
				return super.visitTypeParameter(n, p);
			}
		}.scan(r.unit, null);
		return new ArrayList<int[]>(found.values());
	}

	// a constructor stands for its class
	static Element canonical(Element e) {
		return e.getKind() == ElementKind.CONSTRUCTOR ? e.getEnclosingElement() : e;
	}

	// every whole word equal to the name that is real code (not in a string or comment)
	public static List<int[]> textual(String text, String name) {
		List<int[]> list = new ArrayList<int[]>();
		boolean[] code = CodeMask.flags(text);
		int i = text.indexOf(name);
		while(i >= 0) {
			boolean before = i == 0 || !Character.isJavaIdentifierPart(text.charAt(i - 1));
			boolean after = i + name.length() >= text.length() || !Character.isJavaIdentifierPart(text.charAt(i + name.length()));
			if(before && after && i < code.length && code[i]) {
				list.add(new int[] {i, i + name.length()});
			}
			i = text.indexOf(name, i + 1);
		}
		return list;
	}
}
