package javapad.lang.transform;


import javapad.lang.ImportEditor;
import javapad.lang.JavaAnalyzer;
import javapad.lang.Names;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;

// Renders a type the way the surrounding code would write it: the shortest name that means it here, noting the
// imports it needs (read them with imports() after rendering). Adapted from LocalAssigner's rendering.
public class SourceTypes {
	private final JavaAnalyzer.Result r;
	private final List<TypeElement> enclosing;
	private final Map<String, String> imports = new LinkedHashMap<String, String>();

	public SourceTypes(JavaAnalyzer.Result r, List<TypeElement> enclosing) {
		this.r = r;
		this.enclosing = enclosing == null ? new ArrayList<TypeElement>() : enclosing;
	}

	// The types enclosing the path, innermost first.
	public static List<TypeElement> enclosingTypes(JavaAnalyzer.Result r, com.sun.source.util.TreePath path) {
		List<TypeElement> out = new ArrayList<TypeElement>();
		for(com.sun.source.util.TreePath p = path; p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof com.sun.source.tree.ClassTree) {
				Element e = r.trees.getElement(p);
				if(e instanceof TypeElement) {
					out.add((TypeElement)e);
				}
			}
		}
		return out;
	}

	public Map<String, String> imports() {
		return imports;
	}

	// Adds the noted imports to the text, returning it; an offset in the text must be shifted by deltaFor.
	public String applyImports(String text) {
		for(String qualified : imports.values()) {
			ImportEditor.Edit edit = ImportEditor.addImport(text, qualified, qualified.substring(0, qualified.lastIndexOf('.')));
			if(edit != null) {
				text = ImportEditor.apply(text, edit);
			}
		}
		return text;
	}

	// How much an edit point moves when the imports are applied: the length of the import lines added before it.
	public int importDelta(String text, int at) {
		int delta = 0;
		for(String qualified : imports.values()) {
			ImportEditor.Edit edit = ImportEditor.addImport(text, qualified, qualified.substring(0, qualified.lastIndexOf('.')));
			if(edit != null) {
				if(edit.offset < at + delta) {
					delta += edit.text.length();
				}
				text = ImportEditor.apply(text, edit);
			}
		}
		return delta;
	}

	public String render(TypeMirror type) {
		return render(type, false);
	}

	// The type as source text. argument: whether it is a type argument, where wildcards may be written.
	private String render(TypeMirror type, boolean argument) {
		if(type == null) {
			return "Object";
		}
		if(type.getKind() == TypeKind.ARRAY) {
			return render(((ArrayType)type).getComponentType(), false) + "[]";
		}
		if(type instanceof DeclaredType) {
			DeclaredType declared = (DeclaredType)type;
			TypeElement element = (TypeElement)declared.asElement();
			if(element.getNestingKind() == NestingKind.ANONYMOUS) {
				List<? extends TypeMirror> interfaces = element.getInterfaces();
				return render(interfaces.isEmpty() ? element.getSuperclass() : interfaces.get(0), argument);
			}
			StringBuilder sb = new StringBuilder(nameOf(element));
			if(!declared.getTypeArguments().isEmpty()) {
				sb.append('<');
				for(int i = 0; i < declared.getTypeArguments().size(); i++) {
					sb.append(i > 0 ? ", " : "").append(render(declared.getTypeArguments().get(i), true));
				}
				sb.append('>');
			}
			return sb.toString();
		}
		if(type instanceof WildcardType) {
			WildcardType wildcard = (WildcardType)type;
			if(wildcard.getSuperBound() != null && unnamed(wildcard.getSuperBound())) {
				return "?";
			}
			if(wildcard.getExtendsBound() != null && !unnamed(wildcard.getExtendsBound())) {
				return "? extends " + render(wildcard.getExtendsBound(), false);
			}
			return wildcard.getSuperBound() != null ? "? super " + render(wildcard.getSuperBound(), false) : "?";
		}
		if(type instanceof TypeVariable) {
			TypeVariable variable = (TypeVariable)type;
			String name = variable.asElement().getSimpleName().toString();
			if(SourceVersion.isIdentifier(name)) {
				return name;
			}
			TypeMirror upper = variable.getUpperBound();
			boolean plain = upper.toString().equals("java.lang.Object");
			if(argument) {
				TypeMirror lower = variable.getLowerBound();
				if(lower.getKind() != TypeKind.NULL) {
					return unnamed(lower) ? "?" : "? super " + render(lower, false);
				}
				return plain || upper.toString().contains("capture") ? "?" : "? extends " + render(upper, false);
			}
			return render(upper, false);
		}
		if(type instanceof IntersectionType) {
			return render(((IntersectionType)type).getBounds().get(0), argument);
		}
		if(type.getKind().isPrimitive()) {
			return type.getKind().name().toLowerCase();
		}
		if(type.getKind() == TypeKind.VOID) {
			return "void";
		}
		return "Object";
	}

	// a captured wildcard, which cannot be written down
	private static boolean unnamed(TypeMirror type) {
		return type instanceof TypeVariable && !SourceVersion.isIdentifier(((TypeVariable)type).asElement().getSimpleName().toString());
	}

	// The shortest name that means the type here, noting the import it needs.
	private String nameOf(TypeElement type) {
		String simple = type.getSimpleName().toString();
		String qualified = type.getQualifiedName().toString();
		if(simple.isEmpty()) {
			return qualified;
		}
		if(type.getNestingKind() == NestingKind.LOCAL || enclosing.contains(type)) {
			return simple;
		}
		if(ImportEditor.imports(r.text, false).contains(qualified)) {
			return simple;
		}
		if(type.getEnclosingElement() instanceof TypeElement) {
			TypeElement outer = (TypeElement)type.getEnclosingElement();
			for(TypeElement here : enclosing) {
				if(here.equals(outer) || r.types.isSubtype(r.types.erasure(here.asType()), r.types.erasure(outer.asType()))) {
					return simple;
				}
			}
			return nameOf(outer) + "." + simple;
		}
		int dot = qualified.lastIndexOf('.');
		if(dot < 0) {
			return simple;
		}
		String pkg = qualified.substring(0, dot);
		for(String other : ImportEditor.imports(r.text, false)) {
			if(Names.simple(other).equals(simple)) {
				return qualified;
			}
		}
		for(com.sun.source.tree.Tree declared : r.unit.getTypeDecls()) {
			if(declared instanceof com.sun.source.tree.ClassTree && ((com.sun.source.tree.ClassTree)declared).getSimpleName().contentEquals(simple) && !pkg.equals(ImportEditor.packageOf(r.text))) {
				return qualified;
			}
		}
		String taken = imports.get(simple);
		if(taken != null) {
			return taken.equals(qualified) ? simple : qualified;
		}
		if(!ImportEditor.isVisible(r.text, qualified, pkg)) {
			imports.put(simple, qualified);
		}
		return simple;
	}
}
