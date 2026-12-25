package packetproxy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import packetproxy.model.ListenPort;
import packetproxy.model.Server;

class ProxyUDPForwardTestFixture implements AutoCloseable {

	private static final int CLIENT_TIMEOUT_MILLIS = 5000;
	private static final int WARM_UP_TIMEOUT_MILLIS = 20000;
	private static final int DRAIN_SILENCE_MILLIS = 500;
	private static final int BUFFER_SIZE = 4096;

	enum Failure {
		NONE, NEXT, ALL
	}

	private final DatagramSocket echoSocket;
	private final InetSocketAddress echoAddress;
	private final CountDownLatch injected = new CountDownLatch(1);
	private final AtomicInteger callsWhileArmed = new AtomicInteger();
	private final List<DatagramSocket> clients = new ArrayList<>();
	private final int proxyPort;
	private final InetSocketAddress proxyAddress;
	private volatile Failure failure = Failure.NONE;

	ProxyUDPForwardTestFixture() throws IOException {

		echoSocket = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0));
		echoAddress = (InetSocketAddress) echoSocket.getLocalSocketAddress();
		proxyPort = freeUdpPort();
		proxyAddress = new InetSocketAddress("127.0.0.1", proxyPort);
		Thread echoThread = new Thread(this::echoLoop, "udp-echo");
		echoThread.setDaemon(true);
		echoThread.start();
	}

	ListenPort listenPort() {

		Server server = new Server("127.0.0.1", echoAddress.getPort(), "Sample") {

			@Override
			public InetSocketAddress getAddress() {

				Failure mode = failure;

				if (mode == Failure.NONE) {

					return echoAddress;
				}
				int call = callsWhileArmed.incrementAndGet();

				if (mode == Failure.ALL || call == 1) {

					injected.countDown();
					return InetSocketAddress.createUnresolved("upstream.invalid", 9);
				}

				return echoAddress;
			}
		};

		return new ListenPort(proxyPort, ListenPort.TYPE.UDP_FORWARDER, server, "") {

			@Override
			public Server getServer() {

				return server;
			}
		};
	}

	void arm(Failure mode) {

		callsWhileArmed.set(0);
		failure = mode;
	}

	void disarm() {

		failure = Failure.NONE;
	}

	boolean awaitInjection() throws InterruptedException {

		return injected.await(5, TimeUnit.SECONDS);
	}

	void warmUp() throws IOException {

		// 最初の接続は準備に1秒以上かかることがあり、CLIENT_TIMEOUT_MILLIS の待ち時間を超えるため、長い待ち時間で先に1往復させる
		DatagramSocket warm = newClient(WARM_UP_TIMEOUT_MILLIS);
		assertEquals("w1:echoed", roundTrip("w1", warm, payload("w1", 2)));
	}

	DatagramSocket newClient() throws IOException {

		return newClient(CLIENT_TIMEOUT_MILLIS);
	}

	private DatagramSocket newClient(int timeoutMillis) throws IOException {

		DatagramSocket client = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0));
		client.setSoTimeout(timeoutMillis);
		clients.add(client);

		return client;
	}

	void send(DatagramSocket client, byte[] payload) throws IOException {

		client.send(new DatagramPacket(payload, payload.length, proxyAddress));
	}

	String roundTrip(String label, DatagramSocket client, byte[] payload) throws IOException {

		send(client, payload);
		byte[] received = receive(client);
		String outcome;

		if (received == null) {

			outcome = label + ":timeout";
		} else if (Arrays.equals(payload, received)) {

			outcome = label + ":echoed";
		} else {

			outcome = label + ":mismatch";
		}

		return outcome;
	}

	int drain(DatagramSocket client) throws IOException {

		int previousTimeout = client.getSoTimeout();
		int count = 0;

		try {

			client.setSoTimeout(DRAIN_SILENCE_MILLIS);
			while (receive(client) != null) {

				count++;
			}
		} finally {

			client.setSoTimeout(previousTimeout);
		}

		return count;
	}

	static byte[] payload(String tag, int size) {

		byte[] bytes = new byte[size];
		Arrays.fill(bytes, (byte) 'x');
		byte[] tagBytes = tag.getBytes(StandardCharsets.US_ASCII);
		System.arraycopy(tagBytes, 0, bytes, 0, tagBytes.length);

		return bytes;
	}

	private static byte[] receive(DatagramSocket client) throws IOException {

		DatagramPacket packet = new DatagramPacket(new byte[BUFFER_SIZE], BUFFER_SIZE);

		try {

			client.receive(packet);
		} catch (SocketTimeoutException e) {

			return null;
		}

		return Arrays.copyOf(packet.getData(), packet.getLength());
	}

	private static int freeUdpPort() throws IOException {

		try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {

			return socket.getLocalPort();
		}
	}

	private void echoLoop() {

		byte[] buffer = new byte[BUFFER_SIZE];
		while (true) {

			DatagramPacket packet = new DatagramPacket(buffer, buffer.length);

			try {

				echoSocket.receive(packet);
				echoSocket.send(new DatagramPacket(packet.getData(), packet.getLength(), packet.getSocketAddress()));
			} catch (IOException e) {

				return;
			}
		}
	}

	@Override
	public void close() throws IOException {

		for (DatagramSocket client : clients) {

			client.close();
		}
		echoSocket.close();
	}
}
