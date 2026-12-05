/**
 *	Copyright 2026 Tony Bringardner
 *
 *	Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the License.
 *	You may obtain a copy of the License at
 *
 *	http://www.apache.org/licenses/LICENSE-2.0
 *
 *	Unless required by applicable law or agreed to in writing, software distributed under the License is distributed
 *	on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for
 *	the specific language governing permissions and limitations under the License.
 */
package us.bringardner.fshdb;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import us.bringardner.fsh.dap.base.AbstractDapRequest;
import us.bringardner.fsh.dap.base.BaseDapResponse;
import us.bringardner.fsh.dap.base.BaseEvent;
import us.bringardner.fsh.dap.client.AsyncDapClient;
import us.bringardner.fsh.dap.client.DapErrorException;
import us.bringardner.fsh.dap.event.ExitedEvent;
import us.bringardner.fsh.dap.event.OutputEvent;
import us.bringardner.fsh.dap.event.StoppedEvent;
import us.bringardner.fsh.dap.event.TerminatedEvent;
import us.bringardner.fsh.dap.request.Attach;
import us.bringardner.fsh.dap.request.ConfigurationDone;
import us.bringardner.fsh.dap.request.Continue;
import us.bringardner.fsh.dap.request.Disconnect;
import us.bringardner.fsh.dap.request.Evaluate;
import us.bringardner.fsh.dap.request.Initialize;
import us.bringardner.fsh.dap.request.LoadedSources;
import us.bringardner.fsh.dap.request.Next;
import us.bringardner.fsh.dap.request.Pause;
import us.bringardner.fsh.dap.request.Scopes;
import us.bringardner.fsh.dap.request.SetBreakpoints;
import us.bringardner.fsh.dap.request.SetVariable;
import us.bringardner.fsh.dap.request.StackTrace;
import us.bringardner.fsh.dap.request.StepIn;
import us.bringardner.fsh.dap.request.StepOut;
import us.bringardner.fsh.dap.request.Terminate;
import us.bringardner.fsh.dap.request.Threads;
import us.bringardner.fsh.dap.request.Variables;
import us.bringardner.fsh.dap.response.EvaluateResponse;
import us.bringardner.fsh.dap.response.InitializeResponse;
import us.bringardner.fsh.dap.response.LoadedSourcesResponse;
import us.bringardner.fsh.dap.response.ScopesResponse;
import us.bringardner.fsh.dap.response.SetBreakpointsResponse;
import us.bringardner.fsh.dap.response.SourceResponse;
import us.bringardner.fsh.dap.response.StackTraceResponse;
import us.bringardner.fsh.dap.response.ThreadsResponse;
import us.bringardner.fsh.dap.response.VariablesResponse;
import us.bringardner.fsh.dap.type.Breakpoint;
import us.bringardner.fsh.dap.type.Capabilities;
import us.bringardner.fsh.dap.type.Scope;
import us.bringardner.fsh.dap.type.Source;
import us.bringardner.fsh.dap.type.SourceBreakpoint;
import us.bringardner.fsh.dap.type.StackFrame;
import us.bringardner.fsh.dap.type.Variable;

/**
 * fshdb --attach: a script running in another fshdb (started with --listen), debugged over the
 * Debug Adapter Protocol (parley-fsh-dap's client). The command line (Debugger) uses it as it uses a DebugEngine.
 * <ul>
 * <li>The script's text comes from that fshdb (loadedSources, then source), so list and break
 *     work on what runs there, even on another machine.</li>
 * <li>A script that's running is attached to at once; breakpoints go to it as they're set.
 *     One waiting for a debugger (--suspend) starts with run (or start, which stops before its
 *     first statement) once breakpoints are set.</li>
 * <li>The script's arguments, redirects, trace and code (edit, reload, file) belong to the
 *     fshdb it runs in; those commands say so.</li>
 * </ul>
 * Threads: requests are made on the caller's thread and waited for. What the other fshdb
 * reports (stopped, output, exited) is handled in order on a thread of this target's own, which
 * calls the Listener.
 */
public class RemoteTarget implements DebugTarget {

	/** How long to wait for an answer. */
	static final long TIMEOUT_MS = 15000;
	private static final List<DebugEngine.Frame> NO_FRAMES = Collections.emptyList();
	private static final String WHERE = "the fshdb you attached to";

	private final String address;
	private final AsyncDapClient client;
	private final ExecutorService events;
	// the script's thread, and the id of its top frame, as the other fshdb numbers them
	private volatile long thread = 1;
	private volatile long topFrameId = 1;

	private volatile ScriptFile script;
	private volatile Breakpoints breakpoints;
	private volatile Source source;
	private volatile DebugEngine.Listener listener;
	// breakpoint ids the other fshdb gave -> ours
	private final Map<Long,Breakpoints.Entry> byRemoteId = new ConcurrentHashMap<>();

	// started: running, or waiting for run (--suspend)
	private volatile boolean configured;
	private volatile boolean running;
	private volatile boolean ended;
	private volatile boolean detached;
	private volatile boolean killed;
	private volatile int lastExitCode;
	private volatile boolean paused;
	private volatile int pausedLine = -1;
	private volatile List<DebugEngine.Frame> frames = NO_FRAMES;

	private RemoteTarget(String address, String host, int port) throws IOException {
		this.address = address;
		this.events = Executors.newSingleThreadExecutor(r -> {
			java.lang.Thread t = new java.lang.Thread(r, "fshdb attach events");
			t.setDaemon(true);
			return t;
		});
		try {
			this.client = AsyncDapClient.connect(host, port, new AsyncDapClient.Listener() {
				@Override
				public void event(BaseEvent event) {
					onEvent(event);
				}

				@Override
				public void closed(Throwable cause) {
					execute(RemoteTarget.this::connectionClosed);
				}
			});
		} catch (IOException | RuntimeException e) {
			events.shutdown();
			throw e;
		}
	}

	/** Runs it on the events thread, if that is still there. */
	private void execute(Runnable r) {
		try {
			events.execute(r);
		} catch (java.util.concurrent.RejectedExecutionException e) {
			// closed
		}
	}

	/**
	 * Connects to fshdb --listen and learns its script.
	 * @param spec [HOST:]PORT (the host defaults to the loopback address)
	 */
	public static RemoteTarget connect(String spec) throws IOException {
		InetSocketAddress a = DapAddress.parse(spec);
		String where = a.getHostString()+":"+a.getPort();
		RemoteTarget t;
		try {
			t = new RemoteTarget(where, a.getHostString(), a.getPort());
		} catch (IOException e) {
			throw new IOException("Can't connect to "+spec+": "+Debugger.message(e), e);
		}
		try {
			t.handshake();
		} catch (IOException | RuntimeException e) {
			t.close();
			throw e instanceof IOException ? (IOException) e : new IOException(Debugger.message(e), e);
		}
		return t;
	}

	private void handshake() throws IOException {
		Initialize init = new Initialize();
		init.setClientID("fshdb");
		init.setClientName("fshdb");
		init.setAdapterID("fsh");
		init.setLinesStartAt1(true);
		init.setColumnsStartAt1(true);
		init.setPathFormat("path");
		Capabilities caps = send(init, InitializeResponse.class).getCapabilities();
		if( caps == null || !Boolean.TRUE.equals(caps.getSupportsLoadedSourcesRequest())) {
			throw new IOException(address+" isn't fshdb --listen (it doesn't say which script it runs).");
		}
		List<Source> sources = send(new LoadedSources(), LoadedSourcesResponse.class).getSources();
		if( sources == null || sources.isEmpty()) {
			throw new IOException(address+" has no script.");
		}
		Source src = sources.get(0);
		us.bringardner.fsh.dap.request.Source request = new us.bringardner.fsh.dap.request.Source();
		request.setSource(src);
		request.setSourceReference(src.getSourceReference() == null ? 0 : src.getSourceReference());
		String text = send(request, SourceResponse.class).getContent();
		source = src;
		script = new ScriptFile(src.getPath() != null ? src.getPath() : src.getName(), text == null ? "" : text);
		breakpoints = new Breakpoints(script);
		breakpoints.setChangeListener(this::breakpointsChanged);
		List<us.bringardner.fsh.dap.type.Thread> threads = send(new Threads(), ThreadsResponse.class).getThreads();
		if( threads != null && !threads.isEmpty()) {
			thread = threads.get(0).getId();
			// it's running: debug it from now on
			Attach attach = new Attach();
			attach.setAdditionalProperties(new LinkedHashMap<>());
			send(attach, us.bringardner.fsh.dap.response.AttachResponse.class);
			send(new ConfigurationDone(), us.bringardner.fsh.dap.response.ConfigurationDoneResponse.class);
			configured = true;
			running = true;
		}
	}

	/** Where it's connected (HOST:PORT). */
	public String getAddress() {
		return address;
	}

	/** True if the script is waiting for run (fshdb --listen --suspend). */
	public boolean isWaitingToStart() {
		return !configured && !ended;
	}

	// ---- requests

	/** Sends the request and waits for its response; an error answer (or none) is an IllegalStateException with its text. */
	private <T extends BaseDapResponse> T send(AbstractDapRequest request, Class<T> type) {
		try {
			return client.request(request, type).get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
		} catch (ExecutionException e) {
			Throwable c = e.getCause() == null ? e : e.getCause();
			if( c instanceof DapErrorException ) {
				us.bringardner.fsh.dap.response.ErrorResponse r = ((DapErrorException) c).getResponse();
				String text = r.getError() != null && r.getError().getFormat() != null ? r.getError().getFormat() : r.getMessage();
				throw new IllegalStateException(text, c);
			}
			throw new IllegalStateException(Debugger.message(c), c);
		} catch (TimeoutException e) {
			throw new IllegalStateException("No answer from "+WHERE+".", e);
		} catch (InterruptedException e) {
			java.lang.Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted.", e);
		}
	}

	private static IllegalStateException notHere(String what) {
		return new IllegalStateException(what+" "+WHERE+" (fshdb --listen).");
	}

	// ---- what the other fshdb reports, handled in order on the events thread

	private void onEvent(BaseEvent event) {
		if( event instanceof StoppedEvent ) {
			StoppedEvent body = (StoppedEvent) event;
			execute(()->stoppedAt(body));
		} else if( event instanceof ExitedEvent ) {
			lastExitCode = (int) ((ExitedEvent) event).getExitCode();
		} else if( event instanceof TerminatedEvent ) {
			execute(()->ended(null));
		} else if( event instanceof OutputEvent ) {
			OutputEvent body = (OutputEvent) event;
			String text = body.getOutput();
			if( text != null && !"telemetry".equals(body.getCategory())) {
				execute(()->{
					DebugEngine.Listener l = listener;
					if( l != null ) {
						l.message(text);
					}
				});
			}
		}
	}

	private void stoppedAt(StoppedEvent body) {
		if( body.getThreadId() != null ) {
			thread = body.getThreadId();
		}
		List<DebugEngine.Frame> list;
		try {
			list = fetchFrames();
		} catch (RuntimeException e) {
			list = NO_FRAMES;
		}
		DebugEngine.Frame top = list.isEmpty() ? null : list.get(0);
		int line = top != null && top.inScript ? top.line : -1;
		Breakpoints.Entry bp = null;
		List<Long> ids = body.getHitBreakpointIds();
		if( ids != null && !ids.isEmpty()) {
			bp = byRemoteId.get(ids.get(0));
		}
		DebugEngine.StopReason reason;
		String r = body.getReason() == null ? "" : body.getReason();
		switch (r) {
		case "breakpoint": reason = DebugEngine.StopReason.BREAKPOINT; break;
		case "entry": reason = DebugEngine.StopReason.ENTRY; break;
		case "pause": reason = DebugEngine.StopReason.PAUSE; break;
		default: reason = DebugEngine.StopReason.STEP;
		}
		frames = list;
		pausedLine = line;
		paused = true;
		DebugEngine.Listener l = listener;
		if( l != null ) {
			l.stopped(reason, line, reason == DebugEngine.StopReason.BREAKPOINT ? bp : null);
		}
	}

	private List<DebugEngine.Frame> fetchFrames() {
		StackTrace request = new StackTrace();
		request.setThreadId(thread);
		List<StackFrame> sf = send(request, StackTraceResponse.class).getStackFrames();
		List<DebugEngine.Frame> ret = new ArrayList<>();
		if( sf == null ) {
			return ret;
		}
		if( !sf.isEmpty()) {
			topFrameId = sf.get(0).getId();
		}
		String me = script.getPath();
		for(int i=0; i < sf.size(); i++) {
			StackFrame f = sf.get(i);
			Source s = f.getSource();
			String file = s == null ? "" : s.getPath() != null ? s.getPath() : s.getName() == null ? "" : s.getName();
			boolean inScript = me.equals(file);
			String calls = null;
			if( i > 0 ) {
				DebugEngine.Frame inner = ret.get(i-1);
				calls = "source".equals(inner.name) ? "source "+inner.file : inner.name;
			}
			int line = f.getLine() <= 0 ? -1 : (int) f.getLine();
			ret.add(new DebugEngine.Frame(f.getName(), file, line, inScript, calls));
		}
		return ret;
	}

	private void ended(Exception error) {
		synchronized (this) {
			if( ended ) {
				return;
			}
			ended = true;
			running = false;
			clearPaused();
			notifyAll();
		}
		DebugEngine.Listener l = listener;
		if( l != null ) {
			l.ended(lastExitCode, killed, error);
		}
	}

	private void connectionClosed() {
		if( !ended && !detached ) {
			ended(new IOException("The connection to "+address+" closed."));
		}
	}

	// ---- breakpoints

	private void breakpointsChanged() {
		if( configured && !ended && !detached ) {
			sendBreakpoints();
		}
	}

	/** Sends the enabled breakpoints (all of them: setBreakpoints replaces the script's). */
	private synchronized void sendBreakpoints() {
		List<Breakpoints.Entry> list = new ArrayList<>();
		List<SourceBreakpoint> sbs = new ArrayList<>();
		for(Breakpoints.Entry e : breakpoints.list()) {
			if( !e.breakpoint.isEnabled(false)) {
				continue;
			}
			SourceBreakpoint sb = new SourceBreakpoint();
			sb.setLine(e.fileLine);
			if( e.breakpoint.isConditional()) {
				sb.setCondition(e.breakpoint.getCondition());
			}
			if( e.breakpoint.isHitCount() && e.breakpoint.getHitCount() > 0 ) {
				sb.setHitCondition(String.valueOf(e.breakpoint.getHitCount()));
			}
			list.add(e);
			sbs.add(sb);
		}
		SetBreakpoints request = new SetBreakpoints();
		request.setSource(source);
		request.setBreakpoints(sbs);
		SetBreakpointsResponse r = send(request, SetBreakpointsResponse.class);
		byRemoteId.clear();
		List<Breakpoint> answers = r.getBreakpoints() == null ? List.of() : r.getBreakpoints();
		for(int i=0; i < answers.size() && i < list.size(); i++) {
			Breakpoint b = answers.get(i);
			if( b.getId() != null ) {
				byRemoteId.put(b.getId(), list.get(i));
			}
			if( !b.isVerified()) {
				DebugEngine.Listener l = listener;
				if( l != null ) {
					l.message("breakpoint "+list.get(i).number+" wasn't set"+(b.getMessage() == null ? "" : ": "+b.getMessage()));
				}
			}
		}
	}

	// ---- DebugTarget: settings

	@Override
	public void setListener(DebugEngine.Listener listener) {
		this.listener = listener;
	}

	@Override
	public ScriptFile getScript() {
		return script;
	}

	@Override
	public Breakpoints getBreakpoints() {
		return breakpoints;
	}

	@Override
	public boolean isAttached() {
		return true;
	}

	@Override
	public String getArguments() {
		return "";
	}

	@Override
	public void setArguments(String arguments) {
		throw notHere("The script's arguments are given to");
	}

	@Override
	public String getStdIn() {
		return "";
	}

	@Override
	public String getStdOut() {
		return "";
	}

	@Override
	public String getStdErr() {
		return "";
	}

	@Override
	public void setRedirects(String in, String out, String err) {
		throw notHere("The script's input and output are set in");
	}

	@Override
	public boolean isTrace() {
		return false;
	}

	@Override
	public void setTrace(boolean trace) {
		throw notHere("trace isn't available when attached; the statements run in");
	}

	@Override
	public void setScript(ScriptFile s) {
		throw notHere("The script is chosen by");
	}

	@Override
	public void reload() {
		throw notHere("The script runs (and is edited) in");
	}

	// ---- state

	@Override
	public boolean isRunning() {
		return running && !ended && !detached;
	}

	@Override
	public boolean isDebugging() {
		return true;
	}

	@Override
	public boolean isPaused() {
		return paused;
	}

	@Override
	public int getPausedLine() {
		return paused ? pausedLine : -1;
	}

	@Override
	public int getLastExitCode() {
		return lastExitCode;
	}

	// ---- running

	/** run or start: a script waiting for a debugger (--suspend) starts. */
	@Override
	public void start(boolean debug, boolean stopAtFirst) {
		if( ended || detached ) {
			throw new IllegalStateException("The script has ended.");
		}
		if( configured ) {
			throw new IllegalStateException("The script is already running.");
		}
		if( !debug ) {
			throw new IllegalStateException("exec isn't available when attached; use run.");
		}
		Map<String,Object> config = new LinkedHashMap<>();
		if( stopAtFirst ) {
			config.put("stopOnEntry", Boolean.TRUE);
		}
		Attach attach = new Attach();
		attach.setAdditionalProperties(config);
		send(attach, us.bringardner.fsh.dap.response.AttachResponse.class);
		configured = true;
		sendBreakpoints();
		running = true;
		send(new ConfigurationDone(), us.bringardner.fsh.dap.response.ConfigurationDoneResponse.class);
	}

	private void requirePaused() {
		if( !isRunning()) {
			throw new IllegalStateException("The script isn't running.");
		}
		if( !paused ) {
			throw new IllegalStateException("The script isn't stopped.");
		}
	}

	private void clearPaused() {
		paused = false;
		pausedLine = -1;
		frames = NO_FRAMES;
	}

	@Override
	public void resume() {
		requirePaused();
		clearPaused();
		Continue r = new Continue();
		r.setThreadId(thread);
		send(r, us.bringardner.fsh.dap.response.ContinueResponse.class);
	}

	@Override
	public void step() {
		requirePaused();
		clearPaused();
		StepIn r = new StepIn();
		r.setThreadId(thread);
		send(r, us.bringardner.fsh.dap.response.StepInResponse.class);
	}

	@Override
	public void next() {
		requirePaused();
		clearPaused();
		Next r = new Next();
		r.setThreadId(thread);
		send(r, us.bringardner.fsh.dap.response.NextResponse.class);
	}

	@Override
	public boolean finish() {
		requirePaused();
		if( frames.size() <= 1 ) {
			return false;
		}
		clearPaused();
		StepOut r = new StepOut();
		r.setThreadId(thread);
		send(r, us.bringardner.fsh.dap.response.StepOutResponse.class);
		return true;
	}

	@Override
	public boolean pause() {
		if( !isRunning() || paused ) {
			return false;
		}
		Pause r = new Pause();
		r.setThreadId(thread);
		send(r, us.bringardner.fsh.dap.response.PauseResponse.class);
		return true;
	}

	@Override
	public void kill() {
		if( ended || detached ) {
			return;
		}
		if( !configured ) {
			// it hasn't started: there's nothing to stop yet
			throw new IllegalStateException("The script hasn't started.");
		}
		killed = true;
		clearPaused();
		try {
			send(new Terminate(), us.bringardner.fsh.dap.response.TerminateResponse.class);
		} catch (IllegalStateException e) {
			// the connection is going: the script ends with it, or has
		}
	}

	@Override
	public boolean killAndWait(long millis) {
		kill();
		long until = System.currentTimeMillis()+millis;
		synchronized (this) {
			while( !ended ) {
				long left = until-System.currentTimeMillis();
				if( left <= 0 ) {
					return false;
				}
				try {
					wait(left);
				} catch (InterruptedException e) {
					java.lang.Thread.currentThread().interrupt();
					return ended;
				}
			}
		}
		return true;
	}

	/** Leaves: the script goes on without breakpoints, and the connection closes. */
	@Override
	public void detach() {
		if( detached ) {
			return;
		}
		detached = true;
		clearPaused();
		if( !ended && client.isOpen()) {
			try {
				Disconnect request = new Disconnect();
				request.setTerminateDebuggee(false);
				send(request, us.bringardner.fsh.dap.response.DisconnectResponse.class);
			} catch (IllegalStateException e) {
				// closing anyway
			}
		}
		close();
	}

	/** Closes the connection (detach() first to leave the script running cleanly). */
	public void close() {
		detached = true;
		try {
			client.close();
		} catch (IOException e) {
			// closed
		}
		events.shutdown();
	}

	// ---- the stopped script

	private Map<String,Scope> scopes() {
		Map<String,Scope> ret = new LinkedHashMap<>();
		Scopes request = new Scopes();
		request.setFrameId(topFrameId);
		List<Scope> list = send(request, ScopesResponse.class).getScopes();
		if( list != null ) {
			for(Scope s : list) {
				String key = s.isExpensive() ? "all"
						: s.getPresentationHint() == null ? s.getName() : s.getPresentationHint();
				ret.putIfAbsent(key, s);
			}
		}
		return ret;
	}

	private List<Variable> variablesOf(Scope s) {
		if( s == null || s.getVariablesReference() == 0 ) {
			return List.of();
		}
		Variables request = new Variables();
		request.setVariablesReference(s.getVariablesReference());
		List<Variable> list = send(request, VariablesResponse.class).getVariables();
		return list == null ? List.of() : list;
	}

	@Override
	public Map<String,String> variableList(boolean all) {
		if( !paused ) {
			return null;
		}
		Map<String,Scope> scopes = scopes();
		Map<String,String> ret = new LinkedHashMap<>();
		// $0, $1 ... first, as the command line shows them for a script run here
		for(Variable v : variablesOf(scopes.get("arguments"))) {
			if( !"$#".equals(v.getName())) {
				ret.put(v.getName(), v.getValue());
			}
		}
		for(Variable v : variablesOf(scopes.get(all ? "all" : "locals"))) {
			ret.put(v.getName(), v.getValue());
		}
		return ret;
	}

	@Override
	public boolean hasVariables() {
		return paused;
	}

	@Override
	public String formattedVariable(String name) {
		if( !paused ) {
			return null;
		}
		try {
			Evaluate request = new Evaluate();
			request.setExpression(name);
			request.setFrameId(topFrameId);
			request.setContext("repl");
			return send(request, EvaluateResponse.class).getResult();
		} catch (IllegalStateException e) {
			if( e.getMessage() != null && e.getMessage().endsWith(" is not set")) {
				return null;
			}
			throw e;
		}
	}

	@Override
	public String setVariable(String name, String value) {
		requirePaused();
		String n = DebugTarget.variableName(name);
		Scope locals = scopes().get("locals");
		long ref = locals == null ? 0 : locals.getVariablesReference();
		// quoted, so the value is taken as it is (the other side removes one pair of quotes)
		SetVariable request = new SetVariable();
		request.setVariablesReference(ref);
		request.setArgName(n);
		request.setValue("\""+value+"\"");
		send(request, us.bringardner.fsh.dap.response.SetVariableResponse.class);
		return n;
	}

	@Override
	public List<DebugEngine.Frame> frames() {
		return frames;
	}
}
