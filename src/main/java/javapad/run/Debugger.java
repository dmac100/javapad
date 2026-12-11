package javapad.run;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ArrayReference;
import com.sun.jdi.Bootstrap;
import com.sun.jdi.CharValue;
import com.sun.jdi.Field;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.Location;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
		final StackFrame raw;

		Frame(int index, String className, String method, String sourceName, File file, int line, StackFrame raw) {
			this.index = index;
			this.className = className;
			this.method = method;
			this.sourceName = sourceName;
			this.file = file;
			this.line = line;
			this.raw = raw;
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

	// Called when the breakpoints changed (a gutter click, the menu): reinstalls them in the background.
	public void breakpointsChanged() {
		if(isClosed()) {
			return;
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
		EventSet set;
		ThreadReference thread;
		VirtualMachine machine;
		synchronized(lock) {
			if(pending == null || pendingThread == null || vm == null) {
				return;
			}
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
					stop = true;
					synchronized(lock) {
						pendingThread = ((StepEvent)event).thread();
						clearStep();
					}
				} else if(event instanceof VMDeathEvent || event instanceof VMDisconnectEvent) {
					end = true;
				}
				// a VMStartEvent is just resumed below, like a class prepare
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
						locator.fileFor(className, sourceName), location.lineNumber(), stackFrame));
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
			if(frameIndex < 0 || frameIndex >= frames.size()) {
				return result;
			}
			StackFrame frame = frames.get(frameIndex).raw;
			try {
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
				ObjectReference self = frames.get(found).raw.thisObject();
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
