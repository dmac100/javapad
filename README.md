# JavaPad

A small desktop editor (SWT) for Eclipse-style Java projects. It opens a project folder (`.project` and `.classpath`, created if missing), edits its sources, and builds, runs and tests the project with the JDK it runs on.

![The editor, with the Problems tab](docs/editor.png)

## Features

- **Minimap:** a miniature code preview at the top right of each editor shows up to 400 lines and highlights the visible lines. In longer files the preview scrolls with the editor. Click a location to jump straight there, drag the highlight or use the scroll wheel to scroll. Toggle **View > Show Minimap** from the menu or Ctrl+3 command palette. The minimap replaces the vertical scrollbar while shown, and the choice is remembered across sessions. The marks in the strip beside it line up with the lines in the map.

- **Editor:** syntax colouring (dark and light themes), content assist, imports, quick fixes and formatting, all based on javac's analysis of the project. Selecting an identifier highlights its other uses, and hovering over one shows its type and where it is declared. Errors and warnings are marked in the left margin and on a strip beside the scrollbar (click a mark to go to its line), and files with errors are marked in the sidebar. The view scrolls a page past the last line, so the end of the file can be edited away from the bottom edge.
- **Refactoring:** the Refactor menu (like Eclipse's) holds the transformations of existing code, all within the file in front of you. Refactor > Extract Local Variable declares a variable of the right type (adding imports as needed) for the selected expression: a whole statement such as `names.stream();` becomes the declaration, and part of a statement moves to a declaration above it. With nothing selected it uses the statement at the cursor. It declines where moving the code would not compile or would change how often it runs (loop conditions, for example). Refactor > Extract Method turns the selected statements into a new private method (it asks for a name first, after checking the selection can be extracted) and a call in their place: variables read from outside become parameters, and a variable the selection leaves a value in for code after it becomes the return value. Selecting an expression instead — `tab.editor.getControl()` in `StyledText text = tab.editor.getControl();`, say — extracts just the expression: the new method returns its value and the selection is replaced by a call to it. Refactor > Extract Constant makes a `private static final` field from a selected constant expression. Refactor > Inline Local Variable replaces a local's uses with its initializer and deletes it — refused where the initializer would run more often, the variable is assigned again, or a lambda captures it. Refactor > Convert Local Variable to Field moves the declaration to the top of the type (static in a static method). Refactor > Encapsulate Field makes a field private, generates its getter and setter, and rewrites the field's uses in the file to go through them (`obj.count += 1` becomes `obj.setCount(obj.getCount() + (1))`). Refactor > Introduce Parameter... turns the selected expression into a new parameter of the enclosing method and passes it at every call in the file. Refactor > Rename (Alt+Shift+R) renames the identifier at the cursor, or the selected one, in place: an outline marks the other uses in the file, they follow as the new name is typed, Enter keeps it and Esc puts the old one back. Refactor > Add Static Import, on a call such as `Math.max(a, b)`, adds `import static java.lang.Math.max;` and removes the class name from the file's calls to it; on an unknown call such as `assertEquals(a, b)` it offers the imported and common classes that have that method. Refactor > Pull Up... and Push Down... move members between a class and its superclass or direct subclasses as declared in the same file (a private member pulled up becomes protected; a member that uses what it leaves behind, or is still used by what it leaves, is refused). Refactor > Extract Superclass... picks sibling types and members of the type at the cursor and makes a new superclass beside them holding those members; Extract Interface... does the same for an interface the type comes to implement (widening the chosen methods to public); Extract Class... moves chosen fields into a new container class, leaving delegating accessors on the host so uses read the same. Refactor > Generalize Declared Type... replaces a field's, parameter's or local's type with a supertype, offering only supertypes under which every use still compiles. Refactor > Convert Anonymous Class to Nested... turns `new Foo() { ... }` into a static nested class (refused where the anonymous class captures variables or uses the enclosing instance). Refactor > Move Type to New File takes a secondary or member type into a new top-level file beside this one (same package and imports; qualified uses in this file follow), and opens it. Like the other refactorings these work within the file in front of you.
- **Generation (Source menu):** like Eclipse's Source menu, with a checklist to pick the fields or methods. Source > Generate Getters and Setters creates the accessors a type's fields are missing (an `is` getter for booleans, no setter for a final field), with Getters Only / Setters Only buttons in its checklist to pick just one kind. Source > Generate Constructor using Fields... and Add Constructor from Superclass... add constructors that initialize the chosen fields, or delegate to each superclass constructor not already there. Source > Override/Implement Methods... offers every method of the supertypes the type does not declare yet (the abstract ones ticked), with signatures worked out in this type's terms, so overriding `convert(T)` in a class extending `Base<String>` gives `String convert(String)`. Source > Generate Delegate Methods... writes forwarding methods for a field's type. Source > Generate hashCode() and equals()... and Generate toString()... build the three `Object` methods over the chosen fields (arrays compared and hashed with `java.util.Arrays`), replacing ones already there. Source > Generate Element Comment (Alt+Shift+J) writes a Javadoc stub with `@param`, `@return` and `@throws` over the type, field or method at the cursor.
- **Source editing:** Source > Toggle Comment (Ctrl+/), Add Block Comment (Ctrl+Shift+/) and Remove Block Comment (Ctrl+Shift+\) work on the selected lines; Shift Right/Left indent them, Correct Indentation (Ctrl+I) fixes their indentation, Format (Ctrl+Shift+F) formats the selection, Format Element formats just the method or type around the cursor, Sort Members puts a type's members in order (static fields, fields, constructors, methods, nested types, alphabetical within a kind; a member's comment moves with it), and Clean Up formats the file and organizes its imports in one step. Source > Surround With... (Alt+Shift+Z) wraps the selected statements in a try/catch, try/finally, if, if/else, while or do/while, declining a selection that declares a variable used after it. The editor's right-click menu has the same two menus as Source and Refactor cascades. Source > Externalize Strings... moves the string literal at the cursor (or the literals in a selection) into a `<Type>.properties` file beside the source, replacing each with `ResourceBundle.getBundle("<bundle>").getString("<key>")` (the properties file is written at once; the source change is an ordinary edit to save); Source > Find Broken Externalized Strings lists the file's `getString` keys that have no entry in their bundle's properties file, and jumps to the chosen one. The properties file sits in the source folder, so copy it to the classpath the way your build does (Maven and Gradle resource handling do this for you).
- **Library code:** Open Declaration and Open Implementation on something from the JDK or a jar open it in a read-only tab, at the method. The source is used when there is some: the running JDK's `lib/src.zip` or its versioned `openjdk-<version>` sibling (some Linux distributions package it separately as OpenJDK source), the `sourcepath` attached to the jar in `.classpath`, a `-sources.jar`, `-src.jar` or `.zip` of the same kind beside the jar, or sources inside the jar itself. Otherwise the class is shown as bytecode, disassembled by `javap`. When the project also overrides a library method that has code, Open Implementation lists the library's version too. The files shown are kept in `~/.javapad/library`.
- **Unexpected errors:** an exception inside the IDE opens a dialog with the stack trace (to copy, then continue or exit) instead of ending the program.
- **Tabs:** drag an editor tab along its tab strip to reorder it, onto another group's strip to move it, or onto the edge of an editor to split the view (side by side or stacked); empty groups close themselves. Tabs of the side and bottom panels can be reordered by dragging too; close one with its x and bring it back from View > Show or with Ctrl+3.
- **AI chat:** a bottom tab with a dropdown to choose Claude Code or OpenCode, both running in the multipass virtual machine `claude` (`multipass exec claude -- ...`), so `opencode` has to be installed there too (the pane looks in `~/.opencode/bin` and other usual places if it is not on the login `PATH`). Each prompt is sent with the path of the project; the tab shows that it is waiting and what the AI does meanwhile (its thinking in dim italics, the tools it uses), then the answer (bullets and **bold** are formatted). Claude runs with `-p --permission-mode auto` and OpenCode with `run --auto --format json`; each keeps its own session, so switching AIs keeps both conversations. You type the prompt on the last line and press Enter (Shift+Enter for a new line); Stop (a button beside the AI dropdown, or in the tab's right-click menu) ends the wait and keeps what arrived, and Clear in that menu starts new conversations.
- **Build, run, test:** compiles in process, runs main classes and JUnit 4 or 5 tests, and shows problems, console output (which also takes input; Ctrl+F searches it while it has focus) and test results. **Run > Fix Tests** runs the tests, replaces literal expected values in failed `assertEquals`/`assertArrayEquals` calls with the actual values from the failure messages, and re-runs only the failures until they pass or a round makes no progress.
- **Maven, Gradle, sbt and Ant:** when JavaPad creates a project's `.classpath` (opening a folder that has none, or under **Regenerate Project Files**), its dependencies come from its build file, so they are available when editing, compiling and running. A `pom.xml` gets a Maven classpath container entry (`org.eclipse.m2e.MAVEN2_CLASSPATH_CONTAINER`, as m2e writes) instead of a jar list, and JavaPad expands that container from the POM (resolved transitively from the local Maven repository, `~/.m2/repository` or `maven.repo.local`/`~/.m2/settings.xml`), picking up POM changes on refresh. With no `pom.xml`, a Gradle build (`build.gradle`/`build.gradle.kts`, including version catalogs and `platform(...)` BOMs) lists the jars resolved transitively from the Gradle cache (`~/.gradle/caches/modules-2/files-2.1`, or `gradle.user.home`/`GRADLE_USER_HOME`); failing that, an sbt build (`build.sbt`) lists jars from the Coursier cache (`~/.cache/coursier`, or `COURSIER_CACHE`/`-Dcoursier.cache`); failing that, an Ant build (`build.xml`) lists the jars it explicitly references on a classpath. The `lib/` folder's jars are listed as always. An existing `.classpath` is used as written and left alone, so a different setup keeps running as set up (a Maven container entry in one is expanded from the `pom.xml`); regenerating the project files refreshes the listed dependencies. Nothing is downloaded: an artifact not yet in the local cache is listed with a warning, ready to be picked up once the build tool has fetched it. Gradle support is for single-project builds.
- **Hot swap:** saving while a main class is running puts the changed method bodies into the running program, like Eclipse's hot code replace. Changes the JVM cannot take (added or removed methods or fields, for example) are reported in the console and need a restart. Run > Hot Swap on Save turns it off.
- **Profiler:** Run > Profile runs the project's main class with Java Flight Recorder, and when it exits the Profile tab lists the classes and methods it saw, hottest first, with each method's own time and the time of everything it called.
- **Debugger:** Run > Debug (F9) starts a main class under the Java debugger and opens the Debug tab with the call stack and the variables of each frame. Click the left margin of an editor (or press Ctrl+Shift+B) to set or clear a breakpoint; breakpoints are red dots, kept per file. When the program stops, its line is highlighted, and resting the mouse on a variable in the editor shows its value. Continue (F8), Step Into (Shift+F5), Step Over (F6) and Step Out (F7) move through the program; expanding a frame or an object in the Debug tab shows its variables and fields, and selecting a frame opens its line. Drop to Frame goes back to a caller frame selected in the stack (its side effects are not undone), and Remove All Breakpoints clears every breakpoint.
- **Debug REPL:** the left half of the Debug tab is a REPL that runs Java inside the debugged VM, styled like the AI chat: what you type and what it shows share one text area, with the prompt at the end in its own colour. What you type is compiled as a nested class of the stopped class, so its imports, its private members, `this` and the parameters and locals of the stopped frame are all in scope, and it reads and changes the real objects (their fields, methods and collections), not copies. Enter evaluates (Ctrl+Enter forces it, Shift+Enter or an unfinished block continues it, Up/Down at the edge of the prompt recall earlier snippets), an assignment to a local is written back into the frame, declarations stay available to the calls after them, `import` lines add imports to the session, and names complete with Ctrl+Space, Tab or after a dot, using the editor's completion engine. Snippets run on their own thread, so a slow one does not freeze the window. The right half shows the call stack and, under it, the parameters and locals of the selected frame; the REPL's scope is the innermost frame and its variables have their erased types (no generic arguments). Snippets compile the editor's text of the file, so unsaved or not yet swapped-in edits can differ from the running code, and an unrelated compile error in the file stops them too.
- **Terminal:** a tab with your login shell on a real pseudo-terminal (colours, full-screen programs, scrollback), starting in the project folder.
- **Outline:** the Outline tab in the sidebar lists the types, methods and fields of the open file in source order, highlights the one around the caret, and jumps to the one you choose.
- **Navigation:** open a declaration or implementation, go to a method of the current file by name (Ctrl+O, like Eclipse's quick outline), call hierarchy, open a file by name, search the project's files, a toolbar button (and Ctrl+Alt+W) shows the open file in the sidebar (a Stop button in the Search tab's header ends a long search and keeps what it found).
- **Project tree:** double-clicking (or Enter on) a folder in the sidebar opens it, and when it has only one subfolder that opens too, and so on down the chain while each folder has only one subfolder.
- **Whitespace and line endings:** View > Show Whitespace draws spaces, tabs and the line ending (LF or CRLF) of each line; Source > Convert Line Endings switches a file to Unix or Windows endings. Format and Organize Imports keep the file's line endings, including files with mixed or old Mac (CR) endings.
- **Word wrap:** View > Word Wrap wraps long lines at the editor's width instead of scrolling sideways; the choice is remembered across sessions.
- **Git:** status in the sidebar (untracked files greyed, modified files green, files with merge conflicts marked; modified lines are marked in the editor margin), assume-unchanged toggle, commit (also a toolbar button), branches and the usual commands, a history view with a commit graph, and side by side file comparison, with bars in the margins beside the lines that differ and a strip showing where all the differences are (green added, red removed, blue changed; click one to go to it). **Blame** (editor right-click menu, under Git, or **Git > Blame** in Ctrl+3 for the active editor; choose it again to hide it) colours the line number margin in blocks by the commit each line came from, in soft orange to brown shades suited to the theme, darker for newer, and follows unsaved edits (uncommitted lines stay plain). Rest the mouse on a block for the commit's details, with links to **Show Commit** (its message, files and diffs in a window; double-click a file to compare) and **Show in History**.

| History | Comparing a file with an earlier version |
| --- | --- |
| ![The History tab](docs/history.png) | ![A side by side comparison](docs/compare.png) |

Press **Ctrl+3** to run any menu command, switch to an open tab, or find a git command by name.

## Build and run

```
mvn package                      # target/javapad.jar (everything inside) and lib/ (the jars below)
java -jar target/javapad.jar [project-folder]
```

Without Maven: put the jars in `lib/` on the class path, compile `src/main/java` with `javac`, and run `javapad.JavaPad`. The JDK must provide `jdk.compiler`. The git features need `git` on the PATH.

## Keyboard shortcuts

| Keys | Action |
| --- | --- |
| Ctrl+3 | Run command |
| Ctrl+M | Maximize the editor pane / restore the split layout |
| Ctrl+O | Go to a method in the current file |
| Ctrl+Alt+O | Open project |
| Ctrl+Shift+R | Open file by name |
| Ctrl+F / Ctrl+Shift+H | Find (editor, or console when it has focus) / find in files |
| Ctrl+Space | Content assist |
| Ctrl+click / Esc | Add a cursor / return to one cursor. Type, move, or select with Shift at all cursors together. |
| Ctrl+Shift+Up / Down | Add a cursor one line above / below each current cursor, at the same visual column or the end of a shorter line. |
| Ctrl+1 | Quick fix (import a missing type, or correct a package that does not match the folder) |
| Ctrl+Shift+O / Ctrl+Shift+F | Organize imports / format |
| Alt+Shift+Up / Alt+Shift+Down | Expand / shrink the selection to the enclosing code |
| F3 / Ctrl+T | Open declaration / implementation |
| Alt+Left / Alt+Right | Go to the previous / next location |
| Alt+Shift+R | Rename the identifier at the cursor |
| Shift+Ctrl+L | Extract local variable from the selection |
| Alt+Shift+M | Extract method from the selected statements |
| Alt+Shift+I | Inline the local variable at the cursor |
| Ctrl+Alt+M | Add static import |
| Ctrl+/ / Ctrl+Shift+/ / Ctrl+Shift+\ | Toggle comment / add block comment / remove block comment |
| Ctrl+I | Correct indentation of the selected lines |
| Alt+Shift+J | Generate element comment |
| Alt+Shift+Z | Surround the selection with try/catch, if, while, ... |
| Ctrl+Shift+J | Open test or tested class |
| Ctrl+B | Build |
| Ctrl+R / F11 | Run the active file / repeat the last run |
| F9 | Debug the active file |
| Ctrl+Shift+B | Set or clear a breakpoint at the caret |
| F8 / Shift+F5 / F6 / F7 | Continue / step into / step over / step out |
| Ctrl+F11 | Run the tests |

The menus show the rest.

## Code map

| Package | What it holds |
| --- | --- |
| `javapad.ui` | The SWT window: `MainWindow` (the core IDE), `Theme`, `Icons`, `FileUtil`. Subpackages below. |
| `javapad.plugin` | The feature plugin API: `Plugin`, the `Ide` facade features register with, the command/view registries, and `PluginManager`. |
| `javapad.feature.*` | The independent features, one package each (`git`, `debugger`, `profiler`, `junit`, `chat`, `terminal`, `search`, `callhierarchy`), each with a `…Plugin` that registers its views, commands and editor contributions with the core. A feature can be disabled by listing its id in `~/.javapad/disabled-plugins` or `-Djavapad.disabled=id,…`. |
| `javapad.ui.editor` | The code editor, its tabs, completion, and editing helpers. |
| `javapad.ui.dialog` | Find, command and confirmation dialogs. |
| `javapad.ui.pane` | The core side and bottom panes: project tree, outline, problems, console. |
| `javapad.ui.action` | Rendering the menus, toolbar and Ctrl+3 list from the command registry, the file/navigation/import actions, `LaunchService` (build, run, hot swap, the one running process), and the headless `Automation`. |
| `javapad.lang` | Code intelligence on javac's Tree API (including the outline) and the formatter. No SWT. |
| `javapad.lang.transform` | The engines behind the Source and Refactor menus: generation (getters and setters, constructors, override and delegate stubs, hashCode/equals/toString, element comments, externalized strings), the refactorings (extract, inline, pull up/push down, generalize, convert anonymous, move type, and the rest), and the member-slicing helpers they share. No SWT. |
| `javapad.feature.git.engine` | The `git` command line and what is parsed from it. No SWT. |
| `javapad.run`, `javapad.build` | Compiling and starting programs (the launch service's engines); the debugger, profiler and test engines live with their features. |
| `javapad.model` | The Eclipse project files and `.gitignore` rules. |
| `javapad.feature.junit.runner` | Classes that run inside the edited project's JVM. |

Code style: tabs, `if(`, braces on every block, the opening brace on the same line, one statement per line, fields first.

## Tests

`src/test/java` holds JUnit 4 tests for everything that does not need a display. Run them with JUnitCore against `target/classes`, or from your IDE.

## Headless runs

`Automation` reads `-Djavapad.*` properties (`open`, `action`, `tab`, `shot`, …) so a run can be driven and screenshotted under `xvfb-run`; see the constants at the top of `ui/action/Automation.java`. Run with `-Djavapad.theme=light` for the light theme.
