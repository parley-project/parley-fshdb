package us.bringardner.fshdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import sun.misc.Signal;

/** Ctrl-C ends fshdb --listen and --serve when no script runs (fsh keeps the signal after its first script is made). */
public class TestCtrlC {

	@TempDir
	Path folder;

	private static void ctrlC() {
		Signal.raise(new Signal("INT"));
	}

	@Test
	public void ctrlCEndsFshdbWhenNoScriptRuns() throws Exception {
		AtomicBoolean stopped = new AtomicBoolean();
		try( CtrlC c = new CtrlC(() -> false, () -> stopped.set(true)) ) {
			ctrlC();
			for(int i=0; i < 100 && !stopped.get(); i++) {
				Thread.sleep(50);
			}
			assertTrue(stopped.get());
		}
	}

	@Test
	public void aRunningScriptIsGivenCtrlCAsBefore() throws Exception {
		AtomicBoolean stopped = new AtomicBoolean();
		AtomicBoolean given = new AtomicBoolean();
		sun.misc.SignalHandler scripts = sig -> given.set(true);
		Signal.handle(new Signal("INT"), scripts);
		try( CtrlC c = new CtrlC(() -> true, () -> stopped.set(true)) ) {
			ctrlC();
			for(int i=0; i < 100 && !given.get(); i++) {
				Thread.sleep(50);
			}
			assertTrue(given.get());
			assertFalse(stopped.get());
		}
	}

	@Test
	public void listenWaitingForADebuggerStopsOnCtrlC() throws Exception {
		Path script = folder.resolve("wait.fsh");
		Files.write(script, "echo never\n".getBytes(StandardCharsets.UTF_8));
		CompletableFuture<Integer> listening = new CompletableFuture<>();
		CompletableFuture<Integer> ended = new CompletableFuture<>();
		ByteArrayOutputStream messages = new ByteArrayOutputStream();
		Thread t = new Thread(() -> {
			try {
				ended.complete(ListenMode.run(script.toString(), List.of(), "127.0.0.1:0", true,
						new ByteArrayInputStream(new byte[0]), new PrintStream(new ByteArrayOutputStream()),
						new PrintStream(messages, true, StandardCharsets.UTF_8), listening::complete));
			} catch (Exception e) {
				ended.completeExceptionally(e);
			}
		}, "test listen");
		t.start();
		listening.get(10, TimeUnit.SECONDS);
		ctrlC();
		assertEquals(ListenMode.INTERRUPTED, ended.get(10, TimeUnit.SECONDS));
		t.join(10000);
		assertFalse(t.isAlive());
	}

	@Test
	public void serveStopsOnCtrlC() throws Exception {
		CompletableFuture<Object> started = new CompletableFuture<>();
		CompletableFuture<Integer> ended = new CompletableFuture<>();
		Thread t = new Thread(() -> {
			try {
				ended.complete(Fshdb.serve("127.0.0.1:0", new PrintStream(new ByteArrayOutputStream()), started::complete));
			} catch (Exception e) {
				ended.completeExceptionally(e);
			}
		}, "test serve");
		t.start();
		started.get(10, TimeUnit.SECONDS);
		ctrlC();
		assertEquals(ListenMode.INTERRUPTED, ended.get(10, TimeUnit.SECONDS));
		t.join(10000);
		assertFalse(t.isAlive());
	}
}
