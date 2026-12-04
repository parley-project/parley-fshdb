package us.bringardner.fshdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.fsh.dap.base.BaseEvent;
import us.bringardner.fsh.dap.client.DapClient;
import us.bringardner.fsh.dap.event.OutputEvent;
import us.bringardner.fsh.dap.event.TerminatedEvent;
import us.bringardner.fsh.dap.request.ConfigurationDone;
import us.bringardner.fsh.dap.request.Initialize;
import us.bringardner.fsh.dap.request.Launch;
import us.bringardner.fsh.dap.response.ConfigurationDoneResponse;
import us.bringardner.fsh.dap.response.LaunchResponse;
import us.bringardner.fsh.dap.server.LaunchingServer;

/** fshdb --serve: a debugger launches a script that is on this machine. */
public class TestServe {

	@TempDir
	Path folder;

	@Test
	public void serveTakesNoScript() throws Exception {
		assertEquals(2, Fshdb.run(new String[] {"--serve", "127.0.0.1:0", "script.sh"}));
	}

	@Test
	public void aDebuggerLaunchesAScriptAndSeesItsOutput() throws Exception {
		Path script = folder.resolve("hello.fsh");
		Files.write(script, "echo hello from serve\n".getBytes(StandardCharsets.UTF_8));
		CompletableFuture<LaunchingServer> started = new CompletableFuture<>();
		ByteArrayOutputStream messages = new ByteArrayOutputStream();
		CompletableFuture<Integer> ended = new CompletableFuture<>();
		Thread serving = new Thread(() -> {
			try {
				ended.complete(Fshdb.serve("127.0.0.1:0", new PrintStream(messages, true, StandardCharsets.UTF_8), started::complete));
			} catch (Exception e) {
				ended.completeExceptionally(e);
			}
		}, "test serve");
		serving.start();
		LaunchingServer server = started.get(10, TimeUnit.SECONDS);
		DapClient client = new DapClient(new Socket(InetAddress.getLoopbackAddress(), server.getPort()));
		try {
			Initialize init = new Initialize();
			init.setClientID("test");
			init.setAdapterID("fsh");
			assertTrue(client.request(init).getSuccess());
			client.nextEvent(10000);
			Launch launch = new Launch();
			launch.setAdditionalProperties(Map.of("program", script.toString()));
			client.request(launch, LaunchResponse.class);
			client.request(new ConfigurationDone(), ConfigurationDoneResponse.class);
			StringBuilder out = new StringBuilder();
			for(;;) {
				BaseEvent event = client.nextEvent(10000);
				assertTrue(event != null, "the script didn't end");
				if( event instanceof OutputEvent && "stdout".equals(((OutputEvent) event).getCategory()) ) {
					out.append(((OutputEvent) event).getOutput());
				}
				if( event instanceof TerminatedEvent ) {
					break;
				}
			}
			assertEquals("hello from serve\n", out.toString());
		} finally {
			client.close();
			server.close();
			serving.join(10000);
		}
		assertEquals(0, ended.get(10, TimeUnit.SECONDS));
		assertTrue(messages.toString(StandardCharsets.UTF_8).contains("serving on 127.0.0.1:"), messages.toString(StandardCharsets.UTF_8));
	}
}
