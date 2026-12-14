package javapad.feature.debugger;

import javapad.run.HotSwap;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ArrayReference;
import com.sun.jdi.ArrayType;
import com.sun.jdi.Bootstrap;
import com.sun.jdi.ByteValue;
import com.sun.jdi.CharValue;
import com.sun.jdi.ClassLoaderReference;
import com.sun.jdi.ClassObjectReference;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.InvocationException;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StackFrame;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventQueue;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.StepEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.event.VMStartEvent;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.ClassPrepareRequest;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.EventRequestManager;
import com.sun.jdi.request.StepRequest;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

// The debugger: it attaches to a program started with the JDWP agent, stops it at breakpoints, steps through it and
// reads the values of its variables. The event loop runs on its own thread; the listener is called from there, so the
// UI wraps it in asyncExec.
public class Debugger {
	public static final int STEP_INTO = StepRequest.STEP_INTO;
	public static final int STEP_OVER = StepRequest.STEP_OVER;
	public static final int STEP_OUT = StepRequest.STEP_OUT;
	static final int ATTACH_TIMEOUT_MS = 10000;
	static final int MAX_FRAMES = 200;
	static final int MAX_CHILDREN = 100;

	// called from the debugger's threads, never on the UI thread
	public interface Listener {
		void output(String text, boolean error);

		void stopped(State state);

		void resumed();

		void finished();
	}

	// maps frames to the files of the project, and a file to the class it declares
	public interface SourceLocator {
		File fileFor(String className, String sourceName);

		String classNameFor(File file);
	}

	// A local variable, a parameter, a field, an array element or "this", with its value as text.
	public static final class Variable {
		public final String name;
		public final String type;
		public final String value;
		// true for a method parameter
		public final boolean argument;
		final Value raw;

		Variable(String name, String type, String value, Value raw) {
			this(name, type, value, raw, false);
		}

		Variable(String name, String type, String value, Value raw, boolean argument) {
			this.name = name;
			this.type = type;
			this.value = value;
			this.raw = raw;
			this.argument = argument;
		}

		public boolean expandable() {
			return raw instanceof ObjectReference && !(raw instanceof StringReference);
		}
	}

	// One stack frame, from the innermost (index 0) outwards.
	public static final class Frame {
		public final int index;
		public final String className;
		public final String method;
		public final String sourceName;
		public final File file;
		public final int line;

		Frame(int index, String className, String method, String sourceName, File file, int line) {
			this.index = index;
			this.className = className;
			this.method = method;
			this.sourceName = sourceName;
			this.file = file;
			this.line = line;
		}
	}

	// The program stopped: where, and on which thread.
	public static final class State {
		public final String thread;
		public final List<Frame> frames;

		State(String thread, List<Frame> frames) {
			this.thread = thread;
			this.frames = frames;
		}
	}

	// What evaluating a snippet in the stopped program produced.
	public static final class Invocation {
		public final String text;
		public final boolean error;
		// the value the snippet returned, for writing an assigned local back
		final Value value;

		Invocation(String text, boolean error) {
			this(text, error, null);
		}

		Invocation(String text, boolean error, Value value) {
			this.text = text;
			this.error = error;
			this.value = value;
		}
	}

	private final Breakpoints breakpoints;
	private final SourceLocator locator;
	private final Listener listener;
	private final int port;
	private final Object lock = new Object();
	private VirtualMachine vm;
	private boolean closed;
	private boolean reportedFinished;
	private EventSet pending;
	private ThreadReference pendingThread;
	private List<Frame> frames = new ArrayList<Frame>();
	// the variables of each frame as read at this stop; dropped when the program moves
	private final Map<Integer, List<Variable>> variablesByFrame = new HashMap<Integer, List<Variable>>();
	// set while a snippet runs in the program, so it is not resumed underneath it
	private boolean evaluating;
	// set while a whole REPL evaluation (define, then run) goes on, so breakpoint changes wait for all of it
	private boolean holding;
	// a breakpoint change that came in during an evaluation, applied when it ends
	private boolean breakpointsPending;
	// the running-mode evaluation waiting for its one-step suspension, and a step event left from a timed out one
	private Pause pause;
	private boolean ignoreNextStep;
	private StepRequest stepRequest;
	private final List<EventRequest> breakpointRequests = new ArrayList<EventRequest>();
	private final List<ClassPrepareRequest> prepareRequests = new ArrayList<ClassPrepareRequest>();
	// class name + line of the breakpoints already installed, so a class prepare racing a reinstall adds nothing twice
	private final Set<String> installed = new HashSet<String>();

	public Debugger(Breakpoints breakpoints, SourceLocator locator, Listener listener) {
		this.breakpoints = breakpoints;
		this.locator = locator;
		this.listener = listener;
		this.port = HotSwap.freePort();
	}

	// The VM argument that starts the program waiting for the debugger on a local port.
	public String agentArgument() {
		return "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,quiet=y,address=127.0.0.1:" + port;
	}

	// Connects in the background, installs the breakpoints and then reads events until the program ends or the
	// debugger is closed.
	public void attach() {
		Thread t = new Thread(this::attachAndRun, "debugger");
		t.setDaemon(true);
		t.start();
	}

	void attachAndRun() {
		long until = System.currentTimeMillis() + ATTACH_TIMEOUT_MS;
		Exception last = null;
		while(!isClosed() && System.currentTimeMillis() < until) {
			try {
				VirtualMachine connected = connect();
				synchronized(lock) {
					if(closed) {
						connected.dispose();
						return;
					}
					vm = connected;
				}
				installBreakpoints();
				eventLoop(connected);
				return;
			} catch(Exception e) {
				last = e;
				HotSwap.sleep(100);
			}
		}
		if(!isClosed()) {
			listener.output("Cannot attach the debugger to the program (" + last + ")\n", true);
			finished();
		}
	}

	VirtualMachine connect() throws Exception {
		AttachingConnector socket = null;
		for(AttachingConnector c : Bootstrap.virtualMachineManager().attachingConnectors()) {
			if(c.transport().name().equals("dt_socket")) {
				socket = c;
			}
		}
		if(socket == null) {
			throw new IllegalStateException("no socket connector");
		}
		Map<String, Connector.Argument> args = socket.defaultArguments();
		args.get("hostname").setValue("127.0.0.1");
		args.get("port").setValue(String.valueOf(port));
		if(args.containsKey("timeout")) {
			args.get("timeout").setValue("2000");
		}
		return socket.attach(args);
	}

	boolean isClosed() {
		synchronized(lock) {
			return closed;
		}
	}

	public void close() {
		synchronized(lock) {
			closed = true;
			pending = null;
			pendingThread = null;
			frames = new ArrayList<Frame>();
			variablesByFrame.clear();
			stepRequest = null;
			if(vm != null) {
				try {
					vm.dispose();
				} catch(Exception e) {
					// the program has already gone
				}
				vm = null;
			}
		}
	}

	// The program is suspended at a breakpoint, or after a step.
	public boolean isStopped() {
		synchronized(lock) {
			return pending != null;
		}
	}

	// ---- breakpoints ----

	// Called when the breakpoints changed (a gutter click, the menu): reinstalls them in the background, or after
	// the evaluation that is running now, so no new request can suspend the invoking thread.
	public void breakpointsChanged() {
		if(isClosed()) {
			return;
		}
		synchronized(lock) {
			if(evaluating || holding) {
				breakpointsPending = true;
				return;
			}
		}
		Thread t = new Thread(() -> {
			try {
				installBreakpoints();
			} catch(VMDisconnectedException e) {
				// the program ended meanwhile
			} catch(Exception e) {
				listener.output("Cannot set breakpoints: " + e + "\n", true);
			}
		}, "debugger-breakpoints");
		t.setDaemon(true);
		t.start();
	}

	// Keeps the program from being resumed and breakpoints from being reinstalled while several invocations
	// (the define and the run of one REPL snippet) go on. A snippet that never ends keeps it held: Stop ends the
	// debug session, Continue and Step only report it.
	public void beginEvaluation() {
		synchronized(lock) {
			holding = true;
		}
	}
	public void endEvaluation() {
		boolean refresh;
		synchronized(lock) {
			holding = false;
			refresh = breakpointsPending;
			if(refresh) {
				breakpointsPending = false;
			}
		}
		if(refresh) {
			breakpointsChanged();
		}
	}

	// The end of one JDI invocation: the evaluating flag goes, and deferred breakpoint changes apply when nothing
	// else is going on.
	void finishInvocation() {
		boolean refresh;
		synchronized(lock) {
			evaluating = false;
			variablesByFrame.clear();
			refresh = !holding && breakpointsPending;
			if(refresh) {
				breakpointsPending = false;
			}
		}
		if(refresh) {
			breakpointsChanged();
		}
	}

	// Every breakpoint class gets a prepare request, so a line in a class loaded later still stops; classes that are
	// loaded already get their breakpoint requests now.
	void installBreakpoints() {
		VirtualMachine machine;
		synchronized(lock) {
			machine = vm;
		}
		if(machine == null || isClosed()) {
			return;
		}
		EventRequestManager erm = machine.eventRequestManager();
		List<EventRequest> oldRequests;
		List<ClassPrepareRequest> oldPrepares;
		synchronized(lock) {
			oldRequests = new ArrayList<EventRequest>(breakpointRequests);
			oldPrepares = new ArrayList<ClassPrepareRequest>(prepareRequests);
			breakpointRequests.clear();
			prepareRequests.clear();
			installed.clear();
		}
		for(EventRequest r : oldRequests) {
			try {
				erm.deleteEventRequest(r);
			} catch(Exception e) {
				// already gone with the program
			}
		}
		for(ClassPrepareRequest r : oldPrepares) {
			try {
				erm.deleteEventRequest(r);
			} catch(Exception e) {
				// already gone with the program
			}
		}
		Map<String, List<Integer>> byClass = new HashMap<String, List<Integer>>();
		for(File file : breakpoints.files()) {
			String cls = locator.classNameFor(file);
			if(cls == null) {
				continue;
			}
			List<Integer> lines = byClass.get(cls);
			if(lines == null) {
				lines = new ArrayList<Integer>();
				byClass.put(cls, lines);
			}
			lines.addAll(breakpoints.linesOf(file));
		}
		for(String cls : byClass.keySet()) {
			ClassPrepareRequest request = erm.createClassPrepareRequest();
			request.addClassFilter(cls + "*");
			request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
			request.enable();
			synchronized(lock) {
				prepareRequests.add(request);
			}
		}
		for(ReferenceType type : machine.allClasses()) {
			installIn(type, byClass, erm);
		}
	}

	void installIn(ReferenceType type) {
		VirtualMachine machine;
		synchronized(lock) {
			machine = vm;
		}
		if(machine == null || isClosed()) {
			return;
		}
		Map<String, List<Integer>> byClass = new HashMap<String, List<Integer>>();
		for(File file : breakpoints.files()) {
			String cls = locator.classNameFor(file);
			if(cls != null) {
				List<Integer> lines = byClass.get(cls);
				if(lines == null) {
					lines = new ArrayList<Integer>();
					byClass.put(cls, lines);
				}
				lines.addAll(breakpoints.linesOf(file));
			}
		}
		installIn(type, byClass, machine.eventRequestManager());
	}

	void installIn(ReferenceType type, Map<String, List<Integer>> byClass, EventRequestManager erm) {
		String name = type.name();
		for(Map.Entry<String, List<Integer>> e : byClass.entrySet()) {
			String cls = e.getKey();
			if(!name.equals(cls) && !name.startsWith(cls + "$")) {
				continue;
			}
			for(int line : e.getValue()) {
				String key = name + ":" + line;
				synchronized(lock) {
					if(!installed.add(key)) {
						continue;
					}
				}
				List<Location> locations;
				try {
					locations = type.locationsOfLine(line);
				} catch(Exception ex) {
					continue;
				}
				for(Location location : locations) {
					BreakpointRequest request = erm.createBreakpointRequest(location);
					request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
					request.enable();
					synchronized(lock) {
						breakpointRequests.add(request);
					}
				}
			}
		}
	}

	// ---- stepping and continuing ----

	public void resume() {
		command(null);
	}

	public void step(int depth) {
		command(depth);
	}

	// Continues the program, first setting a step request when a depth is given.
	void command(Integer depth) {
		EventSet set = null;
		ThreadReference thread = null;
		VirtualMachine machine = null;
		boolean busy = false;
		synchronized(lock) {
			if(evaluating || holding) {
				busy = true;
			} else if(pending == null || pendingThread == null || vm == null) {
				return;
			} else {
				machine = vm;
				set = pending;
				thread = pendingThread;
				pending = null;
				pendingThread = null;
				frames = new ArrayList<Frame>();
				variablesByFrame.clear();
				clearStep();
				if(depth != null) {
					StepRequest request = machine.eventRequestManager().createStepRequest(thread, StepRequest.STEP_LINE, depth);
					request.addCountFilter(1);
					request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
					request.enable();
					stepRequest = request;
				}
			}
		}
		if(busy) {
			// a while(true) snippet has no other way out than Stop
			listener.output("A snippet is running in the program: Stop ends it\n", true);
			return;
		}
		try {
			set.resume();
		} catch(Exception e) {
			// the program ended meanwhile
		}
		listener.resumed();
	}

	void clearStep() {
		if(stepRequest != null) {
			try {
				vm.eventRequestManager().deleteEventRequest(stepRequest);
			} catch(Exception e) {
				// the request went with the program
			}
			stepRequest = null;
		}
	}

	// Pops the frames above the given one, so it becomes the top: back to a caller with its state (the side
	// effects of the popped frames stay). popFrames also pops the frame it is given, hence the one just above.
	// Returns the new state, or null.
	public State dropToFrame(int frameIndex) {
		ThreadReference thread;
		synchronized(lock) {
			if(evaluating || holding || pending == null || pendingThread == null || vm == null || frameIndex <= 0 || frameIndex >= frames.size()) {
				return null;
			}
			try {
				if(!vm.canPopFrames()) {
					listener.output("This JVM cannot drop frames\n", true);
					return null;
				}
				thread = pendingThread;
				thread.popFrames(thread.frame(frameIndex - 1));
			} catch(Exception e) {
				listener.output("Cannot drop to frame: " + e + "\n", true);
				return null;
			}
			variablesByFrame.clear();
		}
		return snapshot(thread);
	}

	// ---- events ----

	void eventLoop(VirtualMachine machine) {
		EventQueue queue = machine.eventQueue();
		while(true) {
			EventSet set;
			try {
				set = queue.remove();
			} catch(InterruptedException e) {
				return;
			} catch(VMDisconnectedException e) {
				finished();
				return;
			}
			boolean stop = false;
			boolean end = false;
			// the set was resumed by a pause, so it must not be resumed again below
			boolean resumed = false;
			for(Event event : set) {
				if(event instanceof ClassPrepareEvent) {
					try {
						installIn(((ClassPrepareEvent)event).referenceType());
					} catch(Exception e) {
						// the type went away
					}
				} else if(event instanceof BreakpointEvent) {
					stop = true;
					synchronized(lock) {
						pendingThread = ((BreakpointEvent)event).thread();
					}
				} else if(event instanceof StepEvent) {
					synchronized(lock) {
						if(pause != null) {
							// the step that suspends the program for a REPL evaluation
							Pause p = pause;
							pause = null;
							try {
								p.request.disable();
								vm.eventRequestManager().deleteEventRequest(p.request);
							} catch(Exception e) {
								// the program ended meanwhile
							}
							Object result;
							try {
								result = evaluatePaused(((StepEvent)event).thread(), p);
							} catch(Exception e) {
								result = new Invocation("Cannot evaluate: " + e, true);
							}
							try {
								set.resume();
							} catch(Exception e) {
								// already gone
							}
							resumed = true;
							p.result.complete(result);
						} else if(ignoreNextStep) {
							ignoreNextStep = false;
							try {
								set.resume();
							} catch(Exception e) {
								// already gone
							}
							resumed = true;
						} else {
							stop = true;
							pendingThread = ((StepEvent)event).thread();
							clearStep();
						}
					}
				} else if(event instanceof VMDeathEvent || event instanceof VMDisconnectEvent) {
					end = true;
				}
				// a VMStartEvent is just resumed below, like a class prepare
			}
			if(resumed) {
				continue;
			}
			if(isClosed()) {
				return;
			}
			if(end) {
				try {
					set.resume();
				} catch(Exception e) {
					// already gone
				}
				finished();
				return;
			}
			if(stop) {
				ThreadReference thread;
				synchronized(lock) {
					pending = set;
					thread = pendingThread;
				}
				State state = thread == null ? null : snapshot(thread);
				boolean stillStopped;
				synchronized(lock) {
					stillStopped = pending == set;
				}
				if(state != null && stillStopped) {
					listener.stopped(state);
				}
			} else {
				try {
					set.resume();
				} catch(Exception e) {
					finished();
					return;
				}
			}
		}
	}

	void finished() {
		synchronized(lock) {
			if(reportedFinished) {
				return;
			}
			reportedFinished = true;
			if(closed) {
				return;
			}
		}
		listener.finished();
	}

	// Reads the stack of the suspended thread into frames.
	State snapshot(ThreadReference thread) {
		synchronized(lock) {
			if(vm == null || closed) {
				return null;
			}
			try {
				List<StackFrame> raw = thread.frames();
				List<Frame> found = new ArrayList<Frame>();
				int count = Math.min(raw.size(), MAX_FRAMES);
				for(int i = 0; i < count; i++) {
					StackFrame stackFrame = raw.get(i);
					Location location = stackFrame.location();
					String className = location.declaringType().name();
					String sourceName = sourceName(location);
					found.add(new Frame(i, className, location.method().name(), sourceName,
						locator.fileFor(className, sourceName), location.lineNumber()));
				}
				frames = found;
				variablesByFrame.clear();
				return new State(thread.name(), new ArrayList<Frame>(frames));
			} catch(IncompatibleThreadStateException | VMDisconnectedException e) {
				return null;
			}
		}
	}

	static String sourceName(Location location) {
		try {
			return location.sourceName();
		} catch(AbsentInformationException e) {
			return "";
		}
	}

	// ---- variables ----

	// The variables visible in a frame, "this" first.
	public List<Variable> variables(int frameIndex) {
		synchronized(lock) {
			List<Variable> result = variablesByFrame.get(frameIndex);
			if(result != null) {
				return result;
			}
			result = new ArrayList<Variable>();
			if(pendingThread == null || frameIndex < 0 || frameIndex >= frames.size()) {
				return result;
			}
			try {
				// a StackFrame mirror does not survive an invocation, so it is taken anew
				StackFrame frame = pendingThread.frame(frameIndex);
				ObjectReference self = frame.thisObject();
				if(self != null) {
					result.add(new Variable("this", self.referenceType().name(), render(self), self));
				}
				for(LocalVariable local : frame.visibleVariables()) {
					Value value = frame.getValue(local);
					result.add(new Variable(local.name(), local.typeName(), render(value), value, local.isArgument()));
				}
			} catch(AbsentInformationException e) {
				result.add(new Variable("", "", "No variable information: the class was compiled without -g", null));
			} catch(Exception e) {
				// the frame went away
			}
			variablesByFrame.put(frameIndex, result);
			return result;
		}
	}

	// The fields of an object, or the elements of an array.
	public List<Variable> children(Variable variable) {
		synchronized(lock) {
			List<Variable> result = new ArrayList<Variable>();
			Value raw = variable == null ? null : variable.raw;
			try {
				if(raw instanceof ArrayReference) {
					ArrayReference array = (ArrayReference)raw;
					int count = Math.min(array.length(), MAX_CHILDREN);
					for(int i = 0; i < count; i++) {
						Value element = array.getValue(i);
						result.add(new Variable("[" + i + "]", typeName(element), render(element), element));
					}
					if(array.length() > count) {
						result.add(new Variable("...", "", (array.length() - count) + " more", null));
					}
				} else if(raw instanceof ObjectReference && !(raw instanceof StringReference)) {
					ObjectReference object = (ObjectReference)raw;
					ReferenceType type = object.referenceType();
					for(Field field : type.allFields()) {
						if(field.isSynthetic()) {
							continue;
						}
						Value value = field.isStatic() ? type.getValue(field) : object.getValue(field);
						result.add(new Variable(field.name(), field.typeName(), render(value), value));
					}
				}
			} catch(Exception e) {
				// the program moved on, or the value cannot be read
			}
			return result;
		}
	}

	// The text shown when the mouse rests on a name in the editor: "name = value" of a local, parameter, "this" or
	// a field of "this" in the innermost frame of that file, preferably one stopped at that line; null if unknown.
	public String hoverValue(File file, int line, String word) {
		synchronized(lock) {
			if(pending == null || word == null || word.isEmpty() || file == null) {
				return null;
			}
			int found = -1;
			for(int i = 0; i < frames.size(); i++) {
				Frame frame = frames.get(i);
				if(frame.file == null || !sameFile(frame.file, file)) {
					continue;
				}
				if(frame.line == line) {
					found = i;
					break;
				}
				if(found < 0) {
					found = i;
				}
			}
			if(found < 0) {
				return null;
			}
			for(Variable v : variables(found)) {
				if(v.name.equals(word)) {
					return v.name + " = " + v.value;
				}
			}
			try {
				ObjectReference self = pendingThread.frame(found).thisObject();
				if(self != null) {
					ReferenceType type = self.referenceType();
					for(Field field : type.allFields()) {
						if(field.name().equals(word) && !field.isSynthetic()) {
							Value value = field.isStatic() ? type.getValue(field) : self.getValue(field);
							return word + " = " + render(value);
						}
					}
				}
			} catch(Exception e) {
				return null;
			}
			return null;
		}
	}

	static boolean sameFile(File a, File b) {
		if(a == null || b == null) {
			return false;
		}
		if(a.equals(b)) {
			return true;
		}
		try {
			return a.getCanonicalFile().equals(b.getCanonicalFile());
		} catch(java.io.IOException e) {
			return a.getAbsolutePath().equals(b.getAbsolutePath());
		}
	}

	// ---- evaluating in the program ----

	// Loads a compiled class into the debugged VM (through the class loader of the stopped class) and calls its
	// static run method with the arguments, so the snippet works on the real objects. The debugger's breakpoints
	// are off while it runs.
	public Invocation invoke(int frameIndex, String className, byte[] bytes, List<Value> arguments) {
		ThreadReference thread;
		synchronized(lock) {
			if(evaluating) {
				return new Invocation("Another evaluation is running", true);
			}
			if(pending == null || pendingThread == null || vm == null || frameIndex < 0 || frameIndex >= frames.size()) {
				return new Invocation("Not stopped", true);
			}
			evaluating = true;
			thread = pendingThread;
		}
		try {
			// a StackFrame mirror does not survive an invocation, so it is taken anew
			return invokeNow(thread, thread.frame(frameIndex), className, bytes, arguments);
		} catch(IncompatibleThreadStateException e) {
			return new Invocation("The thread moved on", true);
		} finally {
			finishInvocation();
		}
	}

	// Events of the debugger itself are off while code runs in the program: a breakpoint or a class prepare
	// suspending the invoking thread would interrupt the invocation.
	List<EventRequest> disableEvents() {
		List<EventRequest> disabled = new ArrayList<EventRequest>();
		synchronized(lock) {
			disabled.addAll(breakpointRequests);
			disabled.addAll(prepareRequests);
			if(stepRequest != null) {
				disabled.add(stepRequest);
			}
		}
		for(EventRequest request : disabled) {
			try {
				request.setEnabled(false);
			} catch(Exception e) {
				// the request went with the program
			}
		}
		return disabled;
	}

	void enableEvents(List<EventRequest> disabled) {
		for(EventRequest request : disabled) {
			try {
				request.setEnabled(true);
			} catch(Exception e) {
				// the request went with the program
			}
		}
	}

	Invocation invokeNow(ThreadReference thread, StackFrame frame, String className, byte[] bytes, List<Value> arguments) {
		List<EventRequest> disabled = disableEvents();
		try {
			return invokeOn(thread, frame, className, bytes, arguments);
		} finally {
			enableEvents(disabled);
		}
	}

	// The invocation itself; the caller has already turned the debugger's events off.
	Invocation invokeOn(ThreadReference thread, StackFrame frame, String className, byte[] bytes, List<Value> arguments) {
		try {
			if(!supportsHiddenClasses()) {
				return new Invocation("The REPL needs Java 15 or later; the program runs Java " + vm.version(), true);
			}
			ClassLoaderReference loader = frame.location().declaringType().classLoader();
			if(loader == null) {
				return new Invocation("Cannot run code loaded by the bootstrap class loader", true);
			}
			ArrayReference data = byteArray(thread, bytes);
			ClassType loaderType = jdkClass("java.lang.ClassLoader");
			Method define = method(loaderType, "defineClass", "(Ljava/lang/String;[BII)Ljava/lang/Class;");
			Value defined = loader.invokeMethod(thread, define, Arrays.asList(vm.mirrorOf(className), data, vm.mirrorOf(0), vm.mirrorOf(bytes.length)),
				ObjectReference.INVOKE_SINGLE_THREADED);
			if(!(defined instanceof ClassObjectReference)) {
				return new Invocation("Cannot load the compiled code", true);
			}
			// defining only loads it; initializing links it, and JDI needs the class prepared before it can invoke it
			ClassType classType = jdkClass("java.lang.Class");
			Method forName = method(classType, "forName", "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;");
			ClassObjectReference initialized = (ClassObjectReference)classType.invokeMethod(thread, forName,
				Arrays.asList(vm.mirrorOf(className), vm.mirrorOf(true), loader), ObjectReference.INVOKE_SINGLE_THREADED);
			ReferenceType loaded = initialized.reflectedType();
			Method run = method(loaded, "run", null);
			Value result = ((ClassType)loaded).invokeMethod(thread, run, arguments, ObjectReference.INVOKE_SINGLE_THREADED);
			return new Invocation(renderResult(thread, result), false, result);
		} catch(InvocationException e) {
			return new Invocation("Exception: " + renderResult(thread, e.exception()), true);
		} catch(Exception e) {
			return new Invocation("Cannot evaluate: " + e, true);
		}
	}

	// Calls a method of a class that is already loaded (the REPL's nested class), with the same safeguards. With an
	// enclosing instance, the class is an inner class and is created with it first.
	public Invocation invoke(ReferenceType type, String methodName, Value enclosing, List<Value> arguments) {
		ThreadReference thread;
		synchronized(lock) {
			if(evaluating) {
				return new Invocation("Another evaluation is running", true);
			}
			if(pending == null || pendingThread == null || vm == null) {
				return new Invocation("Not stopped", true);
			}
			evaluating = true;
			thread = pendingThread;
		}
		List<EventRequest> disabled = disableEvents();
		try {
			Method method = method(type, methodName, null);
			Value result;
			if(enclosing == null) {
				result = ((ClassType)type).invokeMethod(thread, method, arguments, ObjectReference.INVOKE_SINGLE_THREADED);
			} else {
				Method constructor = constructorFor((ClassType)type, enclosing);
				if(constructor == null) {
					return new Invocation("No constructor of " + type.name() + " takes " + enclosing.type().name(), true);
				}
				ObjectReference instance = ((ClassType)type).newInstance(thread, constructor, Arrays.asList(enclosing), ObjectReference.INVOKE_SINGLE_THREADED);
				result = instance.invokeMethod(thread, method, arguments, ObjectReference.INVOKE_SINGLE_THREADED);
			}
			return new Invocation(renderResult(thread, result), false, result);
		} catch(InvocationException e) {
			return new Invocation("Exception: " + renderResult(thread, e.exception()), true);
		} catch(Exception e) {
			return new Invocation("Cannot evaluate: " + e, true);
		} finally {
			enableEvents(disabled);
			finishInvocation();
		}
	}

	// The major version of the program's VM, or 0 when not attached.
	public int javaMajor() {
		synchronized(lock) {
			return vm == null ? 0 : majorOf(vm.version());
		}
	}

	static int majorOf(String version) {
		int dot = version.indexOf('.');
		try {
			return Integer.parseInt(dot < 0 ? version : version.substring(0, dot));
		} catch(NumberFormatException e) {
			return 0;
		}
	}

	// defineHiddenClass, which the REPL's classes come from, is Java 15 and later.
	boolean supportsHiddenClasses() {
		int major = javaMajor();
		return major == 0 || major >= 15;
	}

	// Runs code while the program runs: it is suspended by taking one step on a running thread, the code runs
	// from that step's event, and the program goes on.
	public Invocation invokeRunning(String className, byte[] bytes, List<Value> arguments) {
		Object result = pauseFor(new Pause(className, bytes, arguments, 0));
		return result instanceof Invocation ? (Invocation)result : new Invocation("The program did not stop for the snippet", true);
	}

	// A new Object[] in the program while it runs, made the same way (one step, then the array).
	public ArrayReference newObjectArrayRunning(int length) {
		Object result = pauseFor(new Pause(null, null, null, length));
		return result instanceof ArrayReference ? (ArrayReference)result : null;
	}

	// What a one-step pause is for: run a snippet, or make an array.
	static final class Pause {
		final String className;
		final byte[] bytes;
		final List<Value> arguments;
		final int arrayLength;
		final CompletableFuture<Object> result = new CompletableFuture<Object>();
		StepRequest request;

		Pause(String className, byte[] bytes, List<Value> arguments, int arrayLength) {
			this.className = className;
			this.bytes = bytes;
			this.arguments = arguments;
			this.arrayLength = arrayLength;
		}
	}

	// Suspends the running program for a moment: a one-shot step on a running thread, handled in the event loop.
	Object pauseFor(Pause p) {
		boolean wasHolding;
		synchronized(lock) {
			if(evaluating || vm == null || pending != null) {
				return null;
			}
			ThreadReference thread = pickSteppableThread();
			if(thread == null) {
				return null;
			}
			try {
				StepRequest request = vm.eventRequestManager().createStepRequest(thread, StepRequest.STEP_MIN, StepRequest.STEP_INTO);
				request.addCountFilter(1);
				request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
				request.enable();
				p.request = request;
			} catch(Exception e) {
				return null;
			}
			wasHolding = holding;
			holding = true;
			evaluating = true;
			pause = p;
		}
		try {
			return p.result.get(10, TimeUnit.SECONDS);
		} catch(TimeoutException e) {
			synchronized(lock) {
				if(pause == p) {
					pause = null;
					ignoreNextStep = true;
					try {
						p.request.disable();
						vm.eventRequestManager().deleteEventRequest(p.request);
					} catch(Exception ex) {
						// the program ended meanwhile
					}
				}
			}
			return null;
		} catch(Exception e) {
			return null;
		} finally {
			synchronized(lock) {
				if(pause == p) {
					pause = null;
				}
				holding = wasHolding;
			}
			finishInvocation();
		}
	}

	// A thread that is running (or at least not dead), to take the step on.
	ThreadReference pickSteppableThread() {
		try {
			ThreadReference other = null;
			for(ThreadReference thread : vm.allThreads()) {
				if(thread.isSuspended()) {
					continue;
				}
				int status = thread.status();
				if(status == ThreadReference.THREAD_STATUS_RUNNING) {
					if(thread.name().equals("main")) {
						return thread;
					}
					if(other == null) {
						other = thread;
					}
				} else if(other == null && status != ThreadReference.THREAD_STATUS_ZOMBIE) {
					other = thread;
				}
			}
			return other;
		} catch(Exception e) {
			return null;
		}
	}

	// From the step event: runs what the pause asked for, with the debugger's events off.
	Object evaluatePaused(ThreadReference thread, Pause p) {
		List<EventRequest> disabled = disableEvents();
		try {
			if(p.arrayLength > 0) {
				ClassType classType = jdkClass("java.lang.Class");
				Method forName = method(classType, "forName", "(Ljava/lang/String;)Ljava/lang/Class;");
				ClassObjectReference arrayClass = (ClassObjectReference)classType.invokeMethod(thread, forName,
					Arrays.asList(vm.mirrorOf("[Ljava.lang.Object;")), ObjectReference.INVOKE_SINGLE_THREADED);
				ArrayType type = (ArrayType)arrayClass.reflectedType();
				return type.newInstance(p.arrayLength);
			}
			StackFrame frame = invocationFrame(thread);
			if(frame == null) {
				return new Invocation("No class of the program on the stack", true);
			}
			return invokeOn(thread, frame, p.className, p.bytes, p.arguments);
		} catch(Exception e) {
			return new Invocation("Cannot evaluate: " + e, true);
		} finally {
			enableEvents(disabled);
		}
	}

	// A suspended thread of the program, the main one when possible.
	ThreadReference pickInvocationThread() {
		try {
			ThreadReference any = null;
			for(ThreadReference thread : vm.allThreads()) {
				if(invocationFrame(thread) == null) {
					continue;
				}
				if(thread.name().equals("main")) {
					return thread;
				}
				if(any == null) {
					any = thread;
				}
			}
			return any;
		} catch(Exception e) {
			return null;
		}
	}

	// The first frame of the thread whose class came from a class loader (not the JDK's own).
	StackFrame invocationFrame(ThreadReference thread) {
		try {
			int count = Math.min(thread.frameCount(), 50);
			for(int i = 0; i < count; i++) {
				StackFrame frame = thread.frame(i);
				if(frame.location().declaringType().classLoader() != null) {
					return frame;
				}
			}
		} catch(Exception e) {
			// a thread that is not suspended or has gone
		}
		return null;
	}

	// A byte[] in the program, for the class bytes: the array class is asked for by name.
	ArrayReference byteArray(ThreadReference thread, byte[] bytes) throws Exception {
		ClassType classType = jdkClass("java.lang.Class");
		Method forName = method(classType, "forName", "(Ljava/lang/String;)Ljava/lang/Class;");
		ClassObjectReference arrayClass = (ClassObjectReference)classType.invokeMethod(thread, forName, Arrays.asList(vm.mirrorOf("[B")),
			ObjectReference.INVOKE_SINGLE_THREADED);
		ArrayType type = (ArrayType)arrayClass.reflectedType();
		ArrayReference array = type.newInstance(bytes.length);
		List<ByteValue> values = new ArrayList<ByteValue>();
		for(byte b : bytes) {
			values.add(vm.mirrorOf(b));
		}
		array.setValues(values);
		return array;
	}

	// A class of the running JDK that must be loaded (Object, Class, ClassLoader).
	ClassType jdkClass(String name) {
		List<ReferenceType> found = vm.classesByName(name);
		if(found.isEmpty() || !(found.get(0) instanceof ClassType)) {
			throw new IllegalStateException(name + " is not loaded in the program");
		}
		return (ClassType)found.get(0);
	}

	static Method method(ReferenceType type, String name, String signature) {
		List<Method> found = signature == null ? type.methodsByName(name) : type.methodsByName(name, signature);
		if(found.isEmpty()) {
			throw new IllegalStateException("no method " + name + " in " + type.name());
		}
		return found.get(0);
	}

	// The constructor of an inner class that takes its enclosing instance; it is the only one with one argument.
	static Method constructorFor(ClassType type, Value enclosing) {
		Method single = null;
		for(Method m : type.methodsByName("<init>")) {
			List<String> args = m.argumentTypeNames();
			if(args.size() == 1 && args.get(0).equals(enclosing.type().name())) {
				return m;
			}
			if(args.size() == 1 && single == null) {
				single = m;
			}
		}
		return single;
	}

	// A new Object[] in the program (a mirror of it), for the REPL's declared variables.
	public ArrayReference newObjectArray(int length) {
		if(!isStopped()) {
			// while the program runs, it is made during a one-step pause
			return newObjectArrayRunning(length);
		}
		ThreadReference thread;
		synchronized(lock) {
			if(evaluating || pendingThread == null || vm == null) {
				return null;
			}
			thread = pendingThread;
			evaluating = true;
		}
		List<EventRequest> disabled = disableEvents();
		try {
			ClassType classType = jdkClass("java.lang.Class");
			Method forName = method(classType, "forName", "(Ljava/lang/String;)Ljava/lang/Class;");
			ClassObjectReference arrayClass = (ClassObjectReference)classType.invokeMethod(thread, forName,
				Arrays.asList(vm.mirrorOf("[Ljava.lang.Object;")), ObjectReference.INVOKE_SINGLE_THREADED);
			ArrayType type = (ArrayType)arrayClass.reflectedType();
			return type.newInstance(length);
		} catch(Exception e) {
			return null;
		} finally {
			enableEvents(disabled);
			finishInvocation();
		}
	}

	// A value of the program as text: its toString() for objects, elements for arrays.
	String renderResult(ThreadReference thread, Value value) {
		if(value == null) {
			return "null";
		}
		try {
			if(value instanceof ArrayReference) {
				ArrayReference array = (ArrayReference)value;
				StringBuilder sb = new StringBuilder(simpleName(array.referenceType().name())).append(" {");
				int count = Math.min(array.length(), 20);
				for(int i = 0; i < count; i++) {
					if(i > 0) {
						sb.append(", ");
					}
					sb.append(render(array.getValue(i)));
				}
				if(array.length() > count) {
					sb.append(", ...");
				}
				return sb.append("}").toString();
			}
			if(value instanceof ObjectReference && !(value instanceof StringReference)) {
				ObjectReference object = (ObjectReference)value;
				ClassType objectType = jdkClass("java.lang.Object");
				Method toString = method(objectType, "toString", "()Ljava/lang/String;");
				Value text = object.invokeMethod(thread, toString, new ArrayList<Value>(), ObjectReference.INVOKE_SINGLE_THREADED);
				if(text instanceof StringReference) {
					return ((StringReference)text).value();
				}
			}
		} catch(Exception e) {
			// show the value without its toString
		}
		return render(value);
	}

	// Writes the value of an assignment back into the local it assigned, so the frame really changes. Like the
	// other evaluations it runs without the lock held, with the debugger's events off, and marks itself as one.
	boolean setLocal(int frameIndex, String name, Value value) {
		ThreadReference thread;
		synchronized(lock) {
			if(evaluating || pending == null || pendingThread == null || frameIndex < 0 || frameIndex >= frames.size()) {
				return false;
			}
			evaluating = true;
			thread = pendingThread;
		}
		List<EventRequest> disabled = disableEvents();
		try {
			LocalVariable found = null;
			for(LocalVariable local : thread.frame(frameIndex).visibleVariables()) {
				if(local.name().equals(name)) {
					found = local;
					break;
				}
			}
			if(found == null) {
				return false;
			}
			if(value instanceof ObjectReference) {
				value = unbox(found.typeName(), (ObjectReference)value, thread);
			}
			// the unboxing call moved the frame, so it is taken again
			StackFrame frame = thread.frame(frameIndex);
			for(LocalVariable local : frame.visibleVariables()) {
				if(local.name().equals(name)) {
					frame.setValue(local, value);
					return true;
				}
			}
			return false;
		} catch(Exception e) {
			// the local cannot be written (a primitive assigned null, say), or the frame has moved
			return false;
		} finally {
			enableEvents(disabled);
			finishInvocation();
		}
	}

	// A boxed primitive from the Object-returning snippet as the primitive the local holds.
	static Value unbox(String type, ObjectReference value, ThreadReference thread) {
		String method = unboxMethod(type);
		String signature = unboxSignature(type);
		if(method == null || signature == null) {
			return value;
		}
		try {
			ClassType wrapper = (ClassType)value.referenceType();
			Method unbox = method(wrapper, method, signature);
			return value.invokeMethod(thread, unbox, new ArrayList<Value>(), ObjectReference.INVOKE_SINGLE_THREADED);
		} catch(Exception e) {
			return value;
		}
	}

	static String unboxMethod(String type) {
		switch(type) {
		case "boolean":
			return "booleanValue";
		case "byte":
			return "byteValue";
		case "char":
			return "charValue";
		case "short":
			return "shortValue";
		case "int":
			return "intValue";
		case "long":
			return "longValue";
		case "float":
			return "floatValue";
		case "double":
			return "doubleValue";
		default:
			return null;
		}
	}

	static String unboxSignature(String type) {
		switch(type) {
		case "boolean":
			return "()Z";
		case "byte":
			return "()B";
		case "char":
			return "()C";
		case "short":
			return "()S";
		case "int":
			return "()I";
		case "long":
			return "()J";
		case "float":
			return "()F";
		case "double":
			return "()D";
		default:
			return null;
		}
	}

	// A value as a short piece of text: strings quoted, arrays with their length, objects as type@id.
	public static String render(Value value) {
		if(value == null) {
			return "null";
		}
		if(value instanceof StringReference) {
			return quote(((StringReference)value).value());
		}
		if(value instanceof CharValue) {
			return "'" + escape(String.valueOf(((CharValue)value).value())) + "'";
		}
		if(value instanceof ArrayReference) {
			return simpleName(value.type().name()) + " [" + ((ArrayReference)value).length() + "]";
		}
		if(value instanceof ObjectReference) {
			ObjectReference object = (ObjectReference)value;
			return simpleName(object.referenceType().name()) + "@" + object.uniqueID();
		}
		return value.toString();
	}

	static String typeName(Value value) {
		return value == null ? "" : simpleName(value.type().name());
	}

	static String simpleName(String name) {
		return name.substring(name.lastIndexOf('.') + 1);
	}

	static String quote(String s) {
		String shown = s.length() > 120 ? s.substring(0, 120) + "..." : s;
		return "\"" + escape(shown) + "\"";
	}

	static String escape(String s) {
		return s.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t").replace("\"", "\\\"");
	}
}
