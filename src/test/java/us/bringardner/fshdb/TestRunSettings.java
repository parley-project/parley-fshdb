package us.bringardner.fshdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.fsh.debug.RunSettings;
import us.bringardner.fsh.debug.RunSettingsStore;

/** fshdb --settings FILE and --cwd DIR: run settings given on the command line. */
public class TestRunSettings {

	@TempDir
	Path folder;

	@Test
	public void serveAndAttachTakeNoSettings() throws Exception {
		assertEquals(2, Fshdb.run(new String[] {"--serve", "127.0.0.1:0", "--settings", "x.txt"}));
		assertEquals(2, Fshdb.run(new String[] {"--serve", "127.0.0.1:0", "--cwd", "x"}));
		assertEquals(2, Fshdb.run(new String[] {"--attach", "127.0.0.1:1", "--cwd", "x"}));
		assertEquals(2, Fshdb.run(new String[] {"--attach", "127.0.0.1:1", "--settings", "x.txt"}));
	}

	@Test
	public void aMissingSettingsFileIsAnError() throws Exception {
		Path script = folder.resolve("s.fsh");
		Files.write(script, "echo hi\n".getBytes(StandardCharsets.UTF_8));
		IOException e = assertThrows(IOException.class, () -> Fshdb.run(new String[] {
				"--settings", folder.resolve("nothing.txt").toString(), script.toString()}));
		assertTrue(e.getMessage().contains("No run settings file"), e.getMessage());
	}

	@Test
	public void givenSettingsStayWhenTheScriptIsReadAgain() throws Exception {
		Path script = folder.resolve("s.fsh");
		Files.write(script, "echo hi\n".getBytes(StandardCharsets.UTF_8));
		ScriptFile file = new ScriptFile(script.toString());
		file.load();
		file.useSettings(new RunSettings("a b", "", "", "", folder.toString()));
		file.load();
		assertEquals("a b", file.settings().arguments());
		assertEquals(folder.toString(), file.settings().workingDirectory());
		file.useSettings(null);
		assertFalse("a b".equals(file.settings().arguments()));
	}

	@Test
	public void aSettingsFileCanBeWrittenAndReadBack() throws Exception {
		File settings = folder.resolve("run.settings").toFile();
		RunSettingsStore.writeFile(settings, "s.fsh", new RunSettings("one two", "", "", "", folder.toString()));
		RunSettings back = RunSettingsStore.readFile(settings);
		assertEquals("one two", back.arguments());
		assertEquals(folder.toString(), back.workingDirectory());
	}

	@Test
	public void aListeningScriptRunsInTheWorkingDirectory() throws Exception {
		Path script = folder.resolve("where.fsh");
		Files.write(script, "pwd\n".getBytes(StandardCharsets.UTF_8));
		Path work = Files.createDirectory(folder.resolve("work"));
		ByteArrayOutputStream scriptOut = new ByteArrayOutputStream();
		PrintStream out = new PrintStream(scriptOut, true, StandardCharsets.UTF_8);
		PrintStream err = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
		CompletableFuture<Integer> port = new CompletableFuture<>();
		CompletableFuture<Integer> exit = new CompletableFuture<>();
		Thread host = new Thread(() -> {
			try {
				exit.complete(ListenMode.run(script.toString(), List.of(), work.toString(), "127.0.0.1:0", false,
						new ByteArrayInputStream(new byte[0]), out, err, port::complete));
			} catch (Exception e) {
				port.completeExceptionally(e);
				exit.completeExceptionally(e);
			}
		}, "test host");
		host.setDaemon(true);
		host.start();
		try {
			port.get(20, TimeUnit.SECONDS);
			long until = System.currentTimeMillis() + 20000;
			String name = work.getFileName().toString();
			while( !scriptOut.toString(StandardCharsets.UTF_8).contains(name) && System.currentTimeMillis() < until ) {
				Thread.sleep(20);
			}
			assertTrue(scriptOut.toString(StandardCharsets.UTF_8).contains(name), scriptOut.toString(StandardCharsets.UTF_8));
		} finally {
			host.interrupt();
			host.join(5000);
			assertFalse(host.isAlive(), "the listening fshdb didn't end");
		}
	}
}
