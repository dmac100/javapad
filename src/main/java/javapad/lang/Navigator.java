package javapad.lang;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LineMap;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import java.io.File;
import java.net.URI;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeKind;

public class Navigator {
	// The declaration the code at the offset refers to (or declares).
	public static Element elementAt(JavaAnalyzer.Result r, int offset) {
		TreePath at = r.pathAt(offset);
		// The identifier in "new Foo(...)" resolves to the type, but navigation on
		// that name should lead to the constructor selected by javac.
		for(TreePath p = at; p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof NewClassTree) {
				Tree name = ((NewClassTree)p.getLeaf()).getIdentifier();
				if(name instanceof ParameterizedTypeTree) {
					name = ((ParameterizedTypeTree)name).getType();
				}
				long start = r.trees.getSourcePositions().getStartPosition(r.unit, name);
				long end = r.trees.getSourcePositions().getEndPosition(r.unit, name);
				boolean onName = start <= offset && offset <= end;
				// A caret after a diamond or on the call's parentheses still refers
				// to the constructor, not to its enclosing variable declaration.
				boolean onDiamond = end >= 0 && end <= offset && offset <= r.text.length()
					&& r.text.substring((int)end, offset).matches("\\s*<\\s*(?:>\\s*(?:\\(\\s*\\)?)?)?");
				if(onName || onDiamond) {
					Element constructor = r.trees.getElement(p);
					if(constructor != null && constructor.getKind() == ElementKind.CONSTRUCTOR) {
						return constructor;
					}
				}
				break;
			}
		}
		for(TreePath p = at; p != null; p = p.getParentPath()) {
			Tree leaf = p.getLeaf();
			try {
				if(leaf instanceof MethodInvocationTree) {
					Element e = r.trees.getElement(new TreePath(p, ((MethodInvocationTree)leaf).getMethodSelect()));
					if(e != null) {
						return e;
					}
				} else if(leaf instanceof IdentifierTree || leaf instanceof MemberSelectTree || leaf instanceof MethodTree || leaf instanceof ClassTree
					|| leaf instanceof VariableTree || leaf instanceof NewClassTree || leaf instanceof MemberReferenceTree) {
					Element e = r.trees.getElement(p);
					if(e != null) {
						return e;
					}
				}
			} catch(Exception ex) {
				// javac could not resolve this node; fall through to the next candidate
			}
		}
		return null;
	}

	// For a variable, the class of its type; otherwise the element itself.
	public static Element typeOrMethod(Element e) {
		if(e instanceof VariableElement && e.asType().getKind() == TypeKind.DECLARED) {
			return ((DeclaredType)e.asType()).asElement();
		}
		return e;
	}

	public static String keyOf(Element e, JavaAnalyzer.Result r) {
		if(e instanceof ExecutableElement) {
			return CodeModel.methodKey((ExecutableElement)e, r.elements, r.types);
		}
		if(e instanceof TypeElement) {
			return CodeModel.ownerName((TypeElement)e, r.elements);
		}
		return null;
	}

	public static String describe(Element e, JavaAnalyzer.Result r) {
		if(e instanceof ExecutableElement) {
			return CodeModel.methodDisplay((ExecutableElement)e, r.elements, r.types);
		}
		if(e instanceof TypeElement) {
			return ((TypeElement)e).getQualifiedName().toString();
		}
		return e.getSimpleName().toString();
	}

	// The signature of the method called at the offset as javac resolved them for that
	// call (List<String>.add takes String, not E, and returns boolean); null when the offset is not on a call.
	static ExecutableType resolvedType(JavaAnalyzer.Result r, int offset) {
		for(TreePath p = r.pathAt(offset); p != null; p = p.getParentPath()) {
			Tree leaf = p.getLeaf();
			if(leaf instanceof MethodInvocationTree) {
				try {
					TypeMirror t = r.trees.getTypeMirror(new TreePath(p, ((MethodInvocationTree)leaf).getMethodSelect()));
					if(t instanceof ExecutableType) {
						return (ExecutableType)t;
					}
				} catch(Exception ex) {
					// fall back to the declared parameters
				}
				return null;
			}
		}
		return null;
	}

	// A short description of the element at the offset: its type and declaration name.
	public static String tooltip(JavaAnalyzer.Result r, int offset) {
		Element e = elementAt(r, offset);
		if(e == null) {
			return null;
		}
		StringBuilder sb = new StringBuilder();
		if(e instanceof VariableElement) {
			sb.append(e.asType().toString()).append(" ").append(e.getSimpleName());
		} else if(e instanceof ExecutableElement) {
			ExecutableElement m = (ExecutableElement)e;
			ExecutableType resolved = resolvedType(r, offset);
			TypeMirror returns = resolved != null ? resolved.getReturnType() : m.getReturnType();
			if(m.getKind() != ElementKind.CONSTRUCTOR) {
				sb.append(Names.shorten(returns.toString())).append(' ');
			}
			List<String> names = parameterNames(r, m);
			if(resolved != null) {
				sb.append(CodeModel.methodDisplay(m, resolved.getParameterTypes(), names));
			} else {
				sb.append(CodeModel.methodDisplay(m, r.elements, r.types, false, names));
			}
		} else {
			sb.append(describe(e, r));
		}
		String result = sb.toString().trim();
		return result.isEmpty() ? null : result;
	}

	// The parameter names of the method, taken from the source of its class when the class file has none.
	static List<String> parameterNames(JavaAnalyzer.Result r, ExecutableElement m) {
		List<String> names = new ArrayList<String>();
		boolean missing = false;
		for(VariableElement p : m.getParameters()) {
			String name = p.getSimpleName().toString();
			// class files compiled without -parameters name them arg0, arg1, ...
			if(name.matches("arg\\d+")) {
				names.add(null);
				missing = true;
			} else {
				names.add(name);
			}
		}
		if(missing && r.project != null) {
			List<String> fromSource = LibrarySource.parameterNames(r.project, LibrarySource.refOf(r, m));
			if(fromSource != null) {
				for(int i = 0; i < names.size() && i < fromSource.size(); i++) {
					if(names.get(i) == null) {
						names.set(i, fromSource.get(i));
					}
				}
			}
		}
		return names;
	}

	// Where the element is declared in source, or null when it comes from a library.
	public static CodeModel.Place declaration(JavaAnalyzer.Result r, Element e) {
		TreePath path;
		try {
			path = r.trees.getPath(e);
		} catch(Exception ex) {
			return null;
		}
		if(path == null) {
			return null;
		}
		CompilationUnitTree unit = path.getCompilationUnit();
		String name = e.getKind() == ElementKind.CONSTRUCTOR ? e.getEnclosingElement().getSimpleName().toString() : e.getSimpleName().toString();
		long start = r.trees.getSourcePositions().getStartPosition(unit, path.getLeaf());
		if(start < 0) {
			return null;
		}
		String source;
		try {
			source = unit.getSourceFile().getCharContent(true).toString();
		} catch(Exception ex) {
			return null;
		}
		long offset = start;
		if(!name.isEmpty()) {
			int idx = source.indexOf(name, (int)start);
			while(idx >= 0) {
				boolean before = idx == 0 || !Character.isJavaIdentifierPart(source.charAt(idx - 1));
				boolean after = idx + name.length() >= source.length() || !Character.isJavaIdentifierPart(source.charAt(idx + name.length()));
				if(before && after) {
					offset = idx;
					break;
				}
				idx = source.indexOf(name, idx + 1);
			}
		}
		LineMap map = unit.getLineMap();
		long line = map.getLineNumber(offset);
		URI uri = unit.getSourceFile().toUri();
		// a source javac found inside a jar is a library's, which LibrarySource shows
		if(!"file".equals(uri.getScheme())) {
			return null;
		}
		File file = new File(uri);
		return new CodeModel.Place(file, (int)line, (int)(offset - map.getStartPosition(line)) + 1, describe(e, r));
	}
}
