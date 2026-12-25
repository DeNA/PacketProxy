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

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

public class UDPServerSocketTest {

	private UDPServerSocket serverSocket;

	@AfterEach
	public void tearDown() throws Exception {

		if (serverSocket != null) {

			serverSocket.close();
		}
	}

	@Test
	@Timeout(30)
	public void receiveLoopKeepsReceivingAfterWriteToOneConnectionFails() throws Exception {

		int port = freeUdpPort();
		serverSocket = new UDPServerSocket(port);
		FailingFirstConnManager connManager = new FailingFirstConnManager();
		replaceConnManager(serverSocket, connManager);
		List<String> outcomes = new ArrayList<>();
		try (DatagramSocket client = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {

			send(client, port, "first");
			outcomes.add("first-put-entered:" + connManager.firstPutEntered.await(5, TimeUnit.SECONDS));
			send(client, port, "second");
			byte[] recorded = connManager.recorded.poll(5, TimeUnit.SECONDS);
			outcomes.add("second:" + (recorded == null ? "missing" : new String(recorded, StandardCharsets.US_ASCII)));
		}
		assertEquals(List.of("first-put-entered:true", "second:second"), outcomes);
	}

	private static void replaceConnManager(UDPServerSocket target, UDPConnManager replacement) throws Exception {

		var connManagerField = UDPServerSocket.class.getDeclaredField("connManager");
		connManagerField.setAccessible(true);
		connManagerField.set(target, replacement);
	}

	private static void send(DatagramSocket client, int port, String payload) throws IOException {

		byte[] bytes = payload.getBytes(StandardCharsets.US_ASCII);
		client.send(new DatagramPacket(bytes, bytes.length, new InetSocketAddress("127.0.0.1", port)));
	}

	private static int freeUdpPort() throws IOException {

		try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {

			return socket.getLocalPort();
		}
	}

	private static class FailingFirstConnManager extends UDPConnManager {

		private final CountDownLatch firstPutEntered = new CountDownLatch(1);
		private final BlockingQueue<byte[]> recorded = new LinkedBlockingQueue<>();
		private boolean failedFirst;

		@Override
		public void put(DatagramPacket packet) throws IOException {

			if (!failedFirst) {

				failedFirst = true;
				firstPutEntered.countDown();
				throw new IOException("Pipe closed");
			}
			recorded.add(Arrays.copyOf(packet.getData(), packet.getLength()));
		}
	}
}
