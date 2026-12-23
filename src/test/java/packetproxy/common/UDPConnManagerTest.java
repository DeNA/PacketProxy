/*
 * Copyright 2019 DeNA Co., Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package packetproxy.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class UDPConnManagerTest {

	private static final long IDLE_TIMEOUT_MILLIS = 500;
	private static final long IDLE_TIMEOUT_NANOS = TimeUnit.MILLISECONDS.toNanos(IDLE_TIMEOUT_MILLIS);
	private InetSocketAddress clientAddr;
	private UDPConnManager manager;

	@BeforeEach
	public void setUp() {

		clientAddr = new InetSocketAddress("127.0.0.1", 20001);
		manager = new UDPConnManager();
	}

	@AfterEach
	public void tearDown() throws Exception {

		manager.closeAll();
	}

	private DatagramPacket packetFromClient(String text) {

		byte[] data = text.getBytes(StandardCharsets.UTF_8);
		return new DatagramPacket(data, data.length, clientAddr.getAddress(), clientAddr.getPort());
	}

	@Test
	public void testIdleConnectionIsRemovedAndSameAddressGetsNewConnection() throws Exception {

		manager.put(packetFromClient("first"));
		Endpoint first = manager.accept();
		Thread.sleep(IDLE_TIMEOUT_MILLIS + 100);

		assertEquals(List.of(clientAddr), manager.removeIdle(IDLE_TIMEOUT_NANOS));

		manager.put(packetFromClient("second"));
		Endpoint second = manager.accept();
		assertNotNull(second);
		assertNotSame(first, second);
	}

	@Test
	public void testConnectionWithRecentClientTrafficIsKept() throws Exception {

		manager.put(packetFromClient("hello"));

		assertEquals(List.of(), manager.removeIdle(TimeUnit.MINUTES.toNanos(1)));
	}

	@Test
	public void testServerToClientTrafficCountsAsUse() throws Exception {

		manager.put(packetFromClient("request"));
		Thread.sleep(IDLE_TIMEOUT_MILLIS + 100);

		Endpoint endpoint = manager.accept();
		endpoint.getOutputStream().write("response".getBytes(StandardCharsets.UTF_8));
		endpoint.getOutputStream().flush();
		DatagramPacket received = manager.get();

		assertEquals("response", new String(received.getData(), 0, received.getLength(), StandardCharsets.UTF_8));
		assertEquals(List.of(), manager.removeIdle(IDLE_TIMEOUT_NANOS));
	}

	@Test
	public void testClientTrafficOnExistingConnectionCountsAsUse() throws Exception {

		manager.put(packetFromClient("first"));
		Thread.sleep(IDLE_TIMEOUT_MILLIS + 100);

		manager.put(packetFromClient("second"));

		assertEquals(List.of(), manager.removeIdle(IDLE_TIMEOUT_NANOS));
	}
}
