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
import java.io.InputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

import us.bringardner.fsh.dap.request.Launch;
import us.bringardner.fsh.dap.server.Debuggee;
import us.bringardner.fsh.dap.server.DebuggeeHost;
import us.bringardner.fsh.dap.server.LaunchSettings;

/**
 * fshdb --listen: the script runs on this process's console and a debugger attaches over the
 * Debug Adapter Protocol (parley-fsh-dap), one at a time.
 * <p>
 * The script reads the console's input and writes its output and errors there (the shell
 * redirects them: <code>fshdb --listen 5005 script &lt;in &gt;out</code>), and what it writes is
 * also sent to the debugger as output events. It starts at once, or with --suspend when the
 * debugger says its configuration is done, so the breakpoints are in place before its first
 * line. Ctrl-C goes to the script while it runs, and ends fshdb when none runs ({@link CtrlC}). The debugger can go and the script goes on, or restart it (the host makes it again, on the same console); when the script ends the debugger is told, and
 * the connections are closed once it has let go (or after a few seconds).
 */
final class ListenMode {

	/** How long a debugger has, once the script has ended, to read that and let go. */
	private static final long DEBUGGER_LEAVES_MS = 5000;

	/** The exit code of an fshdb that Ctrl-C stopped (128 and the signal's number). */
	static final int INTERRUPTED = 130;

	private ListenMode() {
	}

	/** On this process's own console. @return the script's exit code */
	static int run(String program, List<String> arguments, String address, boolean suspend) throws IOException {
		return run(program, arguments, "", address, suspend);
	}

	/** On this process's own console, in a working directory. @return the script's exit code */
	static int run(String program, List<String> arguments, String workingDirectory, String address, boolean suspend) throws IOException {
		return run(program, arguments, workingDirectory, address, suspend, System.in, System.out, System.err, null);
	}

	/**
	 * On another console.
	 * @param in what the script reads
	 * @param out where the script's output goes
	 * @param err where the script's error output goes, and fshdb's own messages
	 * @param listening told the port that is listened on, once it is (null for no one)
	 * @return the script's exit code, or 2 if the script or its arguments are not valid
	 */
	static int run(String program, List<String> arguments, String address, boolean suspend,
			InputStream in, PrintStream out, PrintStream err, IntConsumer listening) throws IOException {
		return run(program, arguments, "", address, suspend, in, out, err, listening);
	}

	/**
	 * As above, with a working directory.
	 * @param workingDirectory the folder the script starts in, which must exist ("" for the one fshdb started in)
	 */
	static int run(String program, List<String> arguments, String workingDirectory, String address, boolean suspend,
			InputStream in, PrintStream out, PrintStream err, IntConsumer listening) throws IOException {
		Map<String,Object> launch = new LinkedHashMap<>();
		launch.put("program", program);
		launch.put("args", arguments);
		if( workingDirectory != null && !workingDirectory.isBlank() ) {
			launch.put("cwd", workingDirectory);
		}
		Launch request = new Launch();
		request.setAdditionalProperties(launch);
		LaunchSettings settings;
		try {
			settings = LaunchSettings.from(request);
		} catch (LaunchSettings.Invalid e) {
			err.println("fshdb: "+e.getMessage());
			return 2;
		}
		InetSocketAddress where = DapHost.parseAddress(address);
		Debuggee debuggee = new Debuggee(settings, in, out, err);
		// Ctrl-C with no script running (waiting for a debugger, or after the script ended) ends fshdb
		java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
		try( DebuggeeHost host = new DebuggeeHost(debuggee);
				CtrlC ctrlC = new CtrlC(() -> host.getDebuggee().isRunning(), () -> stop.set(true)) ) {
			host.listen(where);
			err.println("[fshdb: listening on "+where.getAddress().getHostAddress()+":"+host.getPort()
					+(suspend ? "; the script starts when a debugger is configured]" : "]"));
			err.flush();
			if( listening != null ) {
				listening.accept(host.getPort());
			}
			if( !suspend ) {
				debuggee.start();
			}
			try {
				// (a debugger's restart puts another script in the host's place: the end that counts is the last one's)
				Debuggee running = host.getDebuggee();
				while( !stop.get() ) {
					if( !running.waitForEnd(1000) ) {
						continue;
					}
					if( host.getDebuggee() == running ) {
						// the debugger reads the end of the script (and lets go) before the connection is closed
						host.waitForNoDebugger(DEBUGGER_LEAVES_MS);
						return host.getDebuggee().getExitCode();
					}
					running = host.getDebuggee();
				}
				// Ctrl-C with no script running
				err.println("[fshdb: stopped]");
				host.getDebuggee().close();
				return INTERRUPTED;
			} catch (InterruptedException e) {
				host.getDebuggee().close();
				Thread.currentThread().interrupt();
				return 1;
			}
		}
	}
}
