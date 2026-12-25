package packetproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static packetproxy.ProxyUDPForwardTestFixture.payload;

import java.lang.reflect.Field;
import java.net.DatagramSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import packetproxy.ProxyUDPForwardTestFixture.Failure;
import packetproxy.model.Database;
import packetproxy.model.ListenPort;
import packetproxy.model.Packets;

@Timeout(60)
public class ProxyUDPForwardFailedConnectionTest {

	// @AfterAll で DB を閉じてから、JUnit が一時ディレクトリを消す
	@TempDir
	static Path databaseDir;

	private ProxyUDPForwardTestFixture fixture;
	private ProxyUDPForward proxy;

	@BeforeAll
	public static void openDatabase() throws Exception {

		Database.getInstance().openAt(databaseDir.resolve("packetproxy.sqlite3").toString());
		// 通信が流れる前に Packets を作っておく（作られていないまま通信が走ると例外になるため）
		Packets.getInstance(false);
	}

	@AfterAll
	public static void closeDatabase() throws Exception {

		try {

			Packets packets = Packets.getInstance();
			Field executorField = Packets.class.getDeclaredField("executor");
			executorField.setAccessible(true);
			ExecutorService executor = (ExecutorService) executorField.get(packets);

			// DB を閉じたあとに書き込みが残っていると、DB のファイルが作り直されて一時ディレクトリを消せない
			executor.shutdown();
			assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));

			Field instanceField = Packets.class.getDeclaredField("instance");
			instanceField.setAccessible(true);
			instanceField.set(null, null);
		} finally {

			Database.getInstance().close();
		}
	}

	@AfterEach
	public void tearDown() throws Exception {

		if (proxy != null) {

			proxy.close();
		}
		if (fixture != null) {

			fixture.close();
		}
	}

	@Test
	public void clientsAreServedWhenNoConnectionFails() throws Exception {

		fixture = new ProxyUDPForwardTestFixture();
		proxy = startProxy(fixture.listenPort());
		fixture.warmUp();
		DatagramSocket clientA = fixture.newClient();
		DatagramSocket clientB = fixture.newClient();
		List<String> outcomes = new ArrayList<>();

		for (int i = 1; i <= 4; i++) {

			outcomes.add(fixture.roundTrip("a" + i, clientA, payload("a" + i, 1000)));
		}
		outcomes.add(fixture.roundTrip("b1", clientB, payload("b1", 2)));
		assertEquals(List.of("a1:echoed", "a2:echoed", "a3:echoed", "a4:echoed", "b1:echoed"), outcomes);
	}

	@Test
	public void otherClientsAreServedAfterOneConnectionFails() throws Exception {

		fixture = new ProxyUDPForwardTestFixture();
		proxy = startProxy(fixture.listenPort());
		fixture.warmUp();
		DatagramSocket clientA = fixture.newClient();
		DatagramSocket clientB = fixture.newClient();
		DatagramSocket clientC = fixture.newClient();
		List<String> outcomes = new ArrayList<>();
		fixture.arm(Failure.NEXT);
		fixture.send(clientA, payload("a1", 1000));
		outcomes.add("injected:" + fixture.awaitInjection());
		outcomes.add(fixture.roundTrip("b1", clientB, payload("b1", 2)));
		for (int i = 2; i <= 4; i++) {

			fixture.send(clientA, payload("a" + i, 1000));
		}
		outcomes.add(fixture.roundTrip("b2", clientB, payload("b2", 2)));
		outcomes.add(fixture.roundTrip("c1", clientC, payload("c1", 2)));
		assertEquals(List.of("injected:true", "b1:echoed", "b2:echoed", "c1:echoed"), outcomes);
	}

	@Test
	public void clientsAreServedAfterEveryConnectionFailsWhileArmed() throws Exception {

		fixture = new ProxyUDPForwardTestFixture();
		proxy = startProxy(fixture.listenPort());
		fixture.warmUp();
		DatagramSocket clientA = fixture.newClient();
		fixture.arm(Failure.ALL);
		for (int i = 1; i <= 200; i++) {

			fixture.send(clientA, payload("a" + i, 100));
			Thread.sleep(5);
		}
		fixture.disarm();
		Thread.sleep(500);
		DatagramSocket clientC = fixture.newClient();
		String c1 = fixture.roundTrip("c1", clientC, payload("c1", 2));
		// 武装中に clientA へ送った分の応答が残っていると、a-last の受信がそれを読んでしまうため、先に捨てる
		fixture.drain(clientA);
		String aLast = fixture.roundTrip("a-last", clientA, payload("a-last", 100));
		assertEquals(List.of("c1:echoed", "a-last:echoed"), List.of(c1, aLast));
	}

	private static ProxyUDPForward startProxy(ListenPort listenPort) throws Exception {

		ProxyUDPForward proxy = new ProxyUDPForward(listenPort);
		proxy.setDaemon(true);
		proxy.start();

		return proxy;
	}
}
