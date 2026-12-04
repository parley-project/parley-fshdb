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

import java.util.function.BooleanSupplier;

import sun.misc.Signal;
import sun.misc.SignalHandler;

/**
 * Ctrl-C for fshdb --listen and --serve. Making a script's console makes fsh take Ctrl-C over, to
 * interrupt the script it runs, and it keeps it after the script has ended: with nothing running,
 * Ctrl-C reached nothing and fshdb could not be stopped. This puts a handler in front of fsh's:
 * while a script runs Ctrl-C goes to it as before, and otherwise it ends fshdb (the handler asked
 * for in <code>onStop</code>).
 * <p>
 * Every script made after this took the signal (a debugger's restart makes one) takes it over again,
 * so a thread puts the handler back when it is not the one in place. Close it to give the signal
 * back as it was.
 */
final class CtrlC implements AutoCloseable {

	private static final long CHECK_MS = 250;

	private final BooleanSupplier scriptRunning;
	private final Runnable onStop;
	private final Signal interrupt = new Signal("INT");
	private final SignalHandler original;
	// fsh's handler, which a running script is given Ctrl-C through
	private volatile SignalHandler scripts;
	private final SignalHandler ours = this::handle;
	private final Thread watcher;
	private volatile boolean closed;

	/**
	 * @param scriptRunning true while a script runs, which is given Ctrl-C
	 * @param onStop what to do when Ctrl-C comes and no script is running (it runs on the signal thread: set a flag, close a socket)
	 */
	CtrlC(BooleanSupplier scriptRunning, Runnable onStop) {
		this.scriptRunning = scriptRunning;
		this.onStop = onStop;
		original = Signal.handle(interrupt, ours);
		scripts = original;
		watcher = new Thread(this::watch, "fshdb-ctrl-c");
		watcher.setDaemon(true);
		watcher.start();
	}

	private void handle(Signal signal) {
		SignalHandler script = scripts;
		if( scriptRunning.getAsBoolean() && script != null && script != SignalHandler.SIG_DFL && script != SignalHandler.SIG_IGN ) {
			script.handle(signal);
		} else {
			onStop.run();
		}
	}

	private void watch() {
		while( !closed ) {
			try {
				Thread.sleep(CHECK_MS);
			} catch (InterruptedException e) {
				return;
			}
			if( closed ) {
				return;
			}
			// (taking the signal shows what had it: ours is the usual answer)
			SignalHandler had = Signal.handle(interrupt, ours);
			if( had != ours ) {
				scripts = had;
			}
		}
	}

	@Override
	public void close() {
		closed = true;
		watcher.interrupt();
		Signal.handle(interrupt, original);
	}
}
