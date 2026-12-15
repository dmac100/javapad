package javapad.feature.junit;

import javapad.plugin.CommandSpec;
import javapad.plugin.EditorMenuItem;
import javapad.plugin.FeaturePlugin;
import javapad.plugin.Ide;
import javapad.plugin.ViewHandle;
import javapad.run.TestFinder;
import javapad.ui.FileUtil;
import javapad.ui.Icons;
import org.eclipse.swt.SWT;

// The JUnit feature: the JUnit view, running tests and the test fixer, on
// top of the launch service. The launch service asks this feature (through
// setTestLauncher) to run a file that is a test class.
public class JUnitPlugin extends FeaturePlugin {
	private JUnitPane pane;
	private JUnitController controller;

	public JUnitPlugin() {
		super("junit");
	}

	protected void startPlugin(Ide ide) {
		pane = new JUnitPane(ide.sideParent(), ide.theme());
		ViewHandle view = track(ide.registerSideView("junit", "JUnit", pane.getControl(), 80, Icons.Icon.TESTS));
		controller = new JUnitController(ide, pane, view.sideTab());
		pane.setOpener(ide::openLine);
		pane.setRunner(specs -> controller.runSpecs(specs));
		pane.setToolbar(controller::rerunAll, controller::rerunFailed, () -> ide.launch().stop(), controller::testsRunning, controller::hasTestRun);
		pane.setFixHandler(controller::fixTests);
		ide.launch().setTestLauncher(f -> TestFinder.isTestClass(FileUtil.contentOf(f)), controller::runTestsIn);
		track(ide.launch().addFinishedListener(20, code -> controller.onFinished()));
		track(ide.launch().addStopListener(controller::onStop));
		track(ide.launch().addIdleListener(controller::onIdle));
		track(ide.launch().addLaunchListener(() -> pane.updateToolbar()));
		track(ide.launch().addStartListener(controller::onMainStart));
		track(ide.commands().register(new CommandSpec("junit.run", "Run Tests").menu("Run", 90).accelerator(SWT.MOD1 | SWT.F11).icon(Icons.Icon.TESTS, 80).action(controller::runTests)));
		track(ide.commands().register(new CommandSpec("junit.fix", "Fix Tests").menu("Run", 100).action(() -> controller.fixTests())));
		track(ide.commands().register(new CommandSpec("junit.atCursor", "Run Test at Cursor").menu("Run", 110).accelerator(SWT.MOD1 | SWT.ALT | 'R').action(controller::runTestAtCursor)));
		track(ide.commands().register(new CommandSpec("junit.rerunAll", "Re-run All Tests").menu("Run", 120).action(controller::rerunAll)));
		track(ide.commands().register(new CommandSpec("junit.rerunFailed", "Re-run Failed Tests").menu("Run", 130).action(controller::rerunFailed)));
		track(ide.addTreeMenuItem(new javapad.plugin.TreeMenuItem("", "Run Tests", 15, () -> controller.runTestsIn(ide.activeTree().selectedFiles()))));
		track(ide.addEditorMenuItem(new EditorMenuItem("", "Run Test at Cursor\tCtrl+Alt+R", 222, tab -> controller.runTestAtCursor()).javaOnly()));
		track(ide.onProjectLoaded(p -> {
			pane.setProject(p);
			pane.clear();
			view.sideTab().setText("JUnit");
		}));
		track(ide.onRestyle(pane::restyle));
		track(ide.automation().registerAction("test", (automation, finish) -> {
			ide.launch().setIdleHook(finish);
			controller.runTests();
		}));
		track(ide.automation().registerAction("fix", (automation, finish) -> {
			ide.launch().setIdleHook(finish);
			if(!controller.fixTests()) {
				// fixTests returned before starting, so nothing else will fire the idle hook
				ide.launch().setIdleHook(null);
				finish.run();
			}
		}));
		track(ide.automation().registerAction("testcursor", (automation, finish) -> {
			ide.launch().setIdleHook(finish);
			controller.runTestAtCursor();
		}));
		track(ide.automation().registerAction("rerunfailed", (automation, finish) -> {
			// run everything, then re-run only what failed
			ide.launch().setIdleHook(() -> {
				ide.launch().setIdleHook(finish);
				controller.runSpecs(controller.failedSpecs());
			});
			controller.runTests();
		}));
	}

	protected void onStop() {
		if(ide() != null) {
			ide().launch().setTestLauncher(null, null);
		}
		pane = null;
		controller = null;
	}
}
