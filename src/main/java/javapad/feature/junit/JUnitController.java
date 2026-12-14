package javapad.feature.junit;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;
import javapad.model.EclipseProject;
import javapad.plugin.Ide;
import javapad.run.Launcher;
import javapad.run.LiveTail;
import javapad.run.TestFinder;
import javapad.ui.FileUtil;
import javapad.ui.action.LaunchService;
import javapad.ui.editor.EditorTab;
import javapad.ui.pane.SideTabs;
import org.eclipse.swt.widgets.Display;

// The JUnit feature's controller: runs tests through the launch service,
// shows their results live, and the test fixer that replaces the expected
// values of failed assertions and re-runs only the failures.
public class JUnitController {
	// Array failures report one differing element per round, so allow enough rounds for a whole array.
	static final int MAX_FIX_ROUNDS = 100;

	private final Display display;
	private final Ide ide;
	private final LaunchService launch;
	private final JUnitPane junitPane;
	private final SideTabs.Tab junitTab;
	// the tests of the last test run that was not a re-run of failures, for "Re-run All"
	private List<String> allSpecs;
	// true while a failing test run is updating expected values and re-running the failures
	private boolean fixingTests;
	private int fixRound;
	// the failures of the last round, and every set of failures seen, so a repeated round means no progress
	private String fixSignatures;
	private final Set<String> fixSeen = new HashSet<String>();
	private final Set<File> parsedReports = new HashSet<File>();
	private final List<TestResult> allResults = new ArrayList<TestResult>();
	private final ConcurrentLinkedQueue<String[]> liveEvents = new ConcurrentLinkedQueue<String[]>();
	private final List<Function<Launcher, List<String>>> pending = new ArrayList<Function<Launcher, List<String>>>();
	private File testRunDir;
	private LiveTail liveTail;

	public JUnitController(Ide ide, JUnitPane junitPane, SideTabs.Tab junitTab) {
		this.ide = ide;
		this.launch = ide.launch();
		this.display = ide.display();
		this.junitPane = junitPane;
		this.junitTab = junitTab;
	}

	private EclipseProject project() {
		return launch.project();
	}

	private void error(String message) {
		ide.error(message);
	}

	public boolean testsRunning() {
		return testRunDir != null && launch.isRunning();
	}

	public boolean hasTestRun() {
		return allSpecs != null;
	}

	public void rerunAll() {
		if(allSpecs != null) {
			runSpecs(allSpecs);
		}
	}

	// runs again the tests that failed in the last run
	public void rerunFailed() {
		List<String> failed = junitPane.failedSpecs();
		if(failed.isEmpty()) {
			return;
		}
		runSpecs(failed, true);
	}

	public List<String> failedSpecs() {
		return junitPane.failedSpecs();
	}

	public boolean fixingTests() {
		return fixingTests;
	}

	// Runs the tests, replaces the expected values of failed equality assertions with the values that were actual,
	// then runs only the failures again. It stops when they pass, when nothing more can be fixed, or when an identical
	// set of failures comes back.
	public boolean fixTests() {
		if(project() == null) {
			error("Open a project first.");
			return false;
		}
		if(fixingTests) {
			ide.console().append("Already fixing tests\n", false);
			return false;
		}
		if(launch.busy() || testsRunning()) {
			ide.console().append("Wait for the current build or test run to finish.\n", true);
			return false;
		}
		fixingTests = true;
		fixRound = 0;
		fixSignatures = null;
		fixSeen.clear();
		ide.console().append("Fixing tests: running them to find assertion failures...\n", false);
		runTests();
		return true;
	}

	// A main program is starting: any test run's directory is forgotten, as startProcess always did.
	public void onMainStart() {
		testRunDir = null;
	}

	// On a stop: a pending chunked run and its fix session are over.
	public void onStop() {
		fixingTests = false;
		pending.clear();
	}

	// When nothing is building or running, a fix session that ended here must not rewrite a later manual run.
	// testRunDir stays set until the finished call has had its chance to apply fixes.
	public void onIdle() {
		if(testRunDir == null && !launch.busy() && pending.isEmpty() && !launch.isRunning()) {
			fixingTests = false;
		}
	}

	public void runTests() {
		runTestsIn(ide.currentFile());
	}

	public void runTestsIn(File target) {
		runTestsIn(Collections.singletonList(target));
	}

	// The tests in all the files and folders; with nothing found in them, every test in the project.
	public void runTestsIn(List<File> targets) {
		if(project() == null) {
			error("Open a project first.");
			return;
		}
		List<File> files = new ArrayList<File>();
		for(File target : targets) {
			for(File f : TestFinder.find(target, project().sourceFolders)) {
				if(!files.contains(f)) {
					files.add(f);
				}
			}
		}
		if(files.isEmpty()) {
			files = TestFinder.findAll(project().sourceFolders);
		}
		if(files.isEmpty()) {
			fixingTests = false;
			ide.console().append("No JUnit test classes found in " + project().name + "\n", true);
			error("No JUnit test classes found in " + project().name);
			launch.done();
			return;
		}
		List<String> specs = new ArrayList<String>();
		for(File f : files) {
			String cls = project().classNameOf(f);
			if(cls != null) {
				specs.add(cls);
			}
		}
		runSpecs(specs);
	}

	public void runTestAtCursor() {
		EditorTab tab = ide.editors().active();
		String cls = tab == null || project() == null ? null : project().classNameOf(tab.file);
		if(cls == null || !TestFinder.isTestClass(tab.editor.getContent())) {
			error("Put the cursor in a JUnit test method.");
			return;
		}
		String method = TestFinder.methodAt(tab.editor.getContent(), tab.editor.getControl().getCaretOffset());
		runSpecs(Arrays.asList(method == null ? cls : cls + "#" + method));
	}

	// specs: class names, or class#method for a single test
	public void runSpecs(List<String> specs) {
		runSpecs(specs, false);
	}

	// keepAllSpecs leaves "Re-run All" on the full suite when only the failures are being run.
	void runSpecs(List<String> specs, boolean keepAllSpecs) {
		if(project() == null) {
			error("Open a project first.");
			launch.done();
			return;
		}
		if(specs.isEmpty()) {
			fixingTests = false;
			ide.console().append("No tests to run\n", true);
			launch.done();
			return;
		}
		launch.setLastLaunch(() -> runSpecs(specs, keepAllSpecs));
		if(!keepAllSpecs) {
			allSpecs = specs;
		}
		launch.build(() -> {
			if(launch.hasErrors()) {
				fixingTests = false;
				return;
			}
			List<String> four = new ArrayList<String>();
			List<String> five = new ArrayList<String>();
			for(String spec : specs) {
				int hash = spec.indexOf('#');
				File f = project().sourceFor(hash < 0 ? spec : spec.substring(0, hash));
				if(f != null && TestFinder.isJupiter(FileUtil.contentOf(f))) {
					five.add(spec);
				} else {
					four.add(spec);
				}
			}
			launch.stopProcess();
			File runDir = newRunDir();
			if(!five.isEmpty()) {
				pending.add(l -> l.junitCommand(five, true, runDir));
			}
			if(!four.isEmpty()) {
				launch.launch(l -> l.junitCommand(four, false, runDir));
			} else if(!pending.isEmpty()) {
				launch.launch(pending.remove(0));
			}
		});
	}

	// The launch service's finished call: collect the reports, then continue a
	// chunked run or a fix round; true when a follow-up process was launched.
	public boolean onFinished() {
		collectReports();
		if(!pending.isEmpty()) {
			launch.launch(pending.remove(0));
			return true;
		}
		boolean again = fixingTests && fixAndRerun();
		List<String> failed = again ? junitPane.failedSpecs() : null;
		finishTestRun();
		junitPane.updateToolbar();
		if(again && failed != null && !failed.isEmpty()) {
			runSpecs(failed, true);
			return true;
		}
		return false;
	}

	File newRunDir() {
		stopLive();
		try {
			testRunDir = Files.createTempDirectory("javapad-tests").toFile();
		} catch(Exception e) {
			testRunDir = new File(project().root, ".javapad/tests");
			testRunDir.mkdirs();
		}
		parsedReports.clear();
		// Each run replaces the previous results; re-running failures must not accumulate stale ones.
		allResults.clear();
		junitPane.beginLive();
		junitTab.setText("JUnit");
		liveEvents.clear();
		liveTail = new LiveTail(Launcher.liveLog(testRunDir), fields -> {
			liveEvents.add(fields);
			display.asyncExec(() -> drainLive());
		});
		liveTail.start();
		return testRunDir;
	}

	void drainLive() {
		String[] fields = liveEvents.poll();
		while(fields != null) {
			if(!junitPane.getControl().isDisposed()) {
				if(!junitTab.selected() && junitPane.total() == 0) {
					junitTab.select();
				}
				junitPane.liveEvent(fields);
			}
			fields = liveEvents.poll();
		}
	}

	void stopLive() {
		if(liveTail != null) {
			liveTail.stop();
			liveTail = null;
		}
		drainLive();
	}

	void collectReports() {
		if(testRunDir == null) {
			return;
		}
		if(liveTail != null) {
			liveTail.flush();
		}
		drainLive();
		List<File> found = new ArrayList<File>();
		findXml(testRunDir, found);
		for(File xml : found) {
			if(parsedReports.add(xml)) {
				try {
					allResults.addAll(JUnitReport.parse(xml));
				} catch(Exception e) {
					e.printStackTrace();
					ide.console().append("Cannot read test report " + xml.getName() + ": " + e + "\n", true);
				}
			}
		}
		if(!allResults.isEmpty() && pending.isEmpty()) {
			junitPane.setResults(new ArrayList<TestResult>(allResults));
		}
	}

	void findXml(File dir, List<File> out) {
		File[] children = dir.listFiles();
		if(children == null) {
			return;
		}
		Arrays.sort(children);
		for(File f : children) {
			if(f.isDirectory()) {
				findXml(f, out);
			} else if(f.getName().endsWith(".xml")) {
				out.add(f);
			}
		}
	}

	// One fix round: when there are still failures and the last round made progress, update their expected values.
	// Returns true when the failed tests should be run again.
	boolean fixAndRerun() {
		int failed = junitPane.failures();
		String signatures = failureSignatures();
		FixOutcome outcome = fixOutcome(failed, fixRound, signatures, fixSignatures, fixSeen);
		if(outcome == FixOutcome.PASSED) {
			ide.console().append("Fixing tests: all tests pass.\n", false);
			fixingTests = false;
			return false;
		}
		if(outcome == FixOutcome.ROUND_LIMIT) {
			ide.console().append("Fixing tests stopped after " + fixRound + " rounds; " + failed + " test(s) still fail.\n", true);
			fixingTests = false;
			return false;
		}
		if(outcome == FixOutcome.REPEATED) {
			ide.console().append("Fixing tests stopped: no progress (" + failed + " test(s) still fail).\n", true);
			fixingTests = false;
			return false;
		}
		int fixed = applyFixes();
		if(fixed == 0) {
			ide.console().append("Fixing tests stopped: no assertion expected values could be updated (" + failed + " test(s) still fail).\n", true);
			fixingTests = false;
			return false;
		}
		fixRound++;
		fixSignatures = signatures;
		fixSeen.add(signatures);
		ide.console().append("Fixing tests: updated " + fixed + " expected value(s); re-running " + failed + " failed test(s)...\n", false);
		return true;
	}

	enum FixOutcome {
		CONTINUE, PASSED, ROUND_LIMIT, REPEATED
	}

	// Decides whether a round can make progress before any source is touched.
	static FixOutcome fixOutcome(int failed, int round, String signatures, String previous, Set<String> seen) {
		if(failed == 0) {
			return FixOutcome.PASSED;
		}
		if(round >= MAX_FIX_ROUNDS) {
			return FixOutcome.ROUND_LIMIT;
		}
		if(signatures.equals(previous) || seen.contains(signatures)) {
			return FixOutcome.REPEATED;
		}
		return FixOutcome.CONTINUE;
	}

	// A stable description of the current failures; when it repeats after a fix round, that round made no progress.
	String failureSignatures() {
		return failureSignatures(allResults);
	}

	static String failureSignatures(List<TestResult> results) {
		List<String> keys = new ArrayList<String>();
		for(TestResult result : results) {
			if(result.bad()) {
				keys.add(result.className + "#" + result.name + "\n" + result.status + "\n" + result.message);
			}
		}
		Collections.sort(keys);
		return String.join("\n--\n", keys);
	}

	// Replaces the expected values of the failed assertions in their source files, saving open editors.
	int applyFixes() {
		Map<File, List<TestResult>> byFile = new LinkedHashMap<File, List<TestResult>>();
		for(TestResult result : allResults) {
			if(result.status != TestResult.FAILED) {
				continue;
			}
			File file = project().sourceFor(result.className);
			if(file != null) {
				byFile.computeIfAbsent(file, f -> new ArrayList<TestResult>()).add(result);
			}
		}
		int total = 0;
		for(Map.Entry<File, List<TestResult>> entry : byFile.entrySet()) {
			File file = entry.getKey();
			EditorTab tab = launch.tabFor(file);
			try {
				String source = tab != null ? tab.editor.getContent() : new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
				TestFixer.Result fixed = TestFixer.fix(source, entry.getValue());
				if(!fixed.changed()) {
					continue;
				}
				if(tab != null) {
					tab.editor.replaceContentMinimal(fixed.content);
					tab.save();
				} else {
					Files.write(file.toPath(), fixed.content.getBytes(StandardCharsets.UTF_8));
				}
				total += fixed.count;
				ide.console().append("Updated " + fixed.count + " expected value(s) in " + project().relative(file) + "\n", false);
			} catch(IOException | RuntimeException e) {
				ide.console().append("Cannot update " + project().relative(file) + ": " + e + "\n", true);
			}
		}
		return total;
	}

	void finishTestRun() {
		if(testRunDir == null) {
			return;
		}
		stopLive();
		int failed = junitPane.failures();
		int total = junitPane.total();
		junitTab.setText(total == 0 ? "JUnit" : failed == 0 ? "JUnit (" + total + " passed)" : "JUnit (" + failed + " of " + total + " failed)");
		junitTab.select();
		FileUtil.deleteRecursive(testRunDir);
		testRunDir = null;
		junitPane.updateToolbar();
	}
}
