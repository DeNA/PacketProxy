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
package packetproxy;

import static packetproxy.util.Logging.errWithStackTrace;
import static packetproxy.util.Logging.log;

import java.net.InetSocketAddress;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import packetproxy.common.Endpoint;
import packetproxy.common.UDPServerSocket;
import packetproxy.common.UDPSocketEndpoint;
import packetproxy.model.ListenPort;

public class ProxyUDPForward extends Proxy {

	// UDP には接続の終わりを知らせる合図が無いので、両方向とも通信が無い時間で判断する。
	// 5分は、RFC 4787 の REQ-5 が NAT の UDP の対応付けに勧める既定値の下限。
	private static final long IDLE_TIMEOUT_MILLIS = 5 * 60 * 1000;

	private ListenPort listen_info;
	private UDPServerSocket listen_socket;
	private final long idleTimeoutNanos;
	private final ScheduledExecutorService idleChecker;
	private final Map<InetSocketAddress, ActiveConnection> activeConnections = new LinkedHashMap<>();
	private final Object connectionsLock = new Object();
	private volatile boolean closed = false;

	private static class ActiveConnection {
		private final DuplexAsync duplex;
		private final UDPSocketEndpoint serverEndpoint;
		private final int duplexHash;

		ActiveConnection(DuplexAsync duplex, UDPSocketEndpoint serverEndpoint, int duplexHash) {
			this.duplex = duplex;
			this.serverEndpoint = serverEndpoint;
			this.duplexHash = duplexHash;
		}
	}

	public ProxyUDPForward(ListenPort listen_info) throws Exception {
		this(listen_info, IDLE_TIMEOUT_MILLIS);
	}

	ProxyUDPForward(ListenPort listen_info, long idleTimeoutMillis) throws Exception {
		this.listen_info = listen_info;
		this.idleTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(idleTimeoutMillis);
		listen_socket = new UDPServerSocket(listen_info.getPort());
		idleChecker = Executors.newSingleThreadScheduledExecutor(runnable -> {
			Thread thread = new Thread(runnable, "ProxyUDPForward-idle-checker");
			thread.setDaemon(true);
			return thread;
		});
		long checkIntervalMillis = Math.max(1, idleTimeoutMillis / 5);
		idleChecker.scheduleWithFixedDelay(this::checkIdleConnections, checkIntervalMillis, checkIntervalMillis,
				TimeUnit.MILLISECONDS);
	}

	@Override
	public void run() {
		try {

			while (!closed) {
				try {

					Endpoint client_endpoint = listen_socket.accept();
					log("accept");

					InetSocketAddress clientAddr = client_endpoint.getAddress();
					try {

						registerConnection(clientAddr, openConnection(client_endpoint));
					} catch (Exception e) {

						// 登録を残すと、読み手のいないパイプが埋まった時点で受信スレッドが止まる
						listen_socket.removeConnection(clientAddr);
						throw e;
					}
				} catch (Exception e) {

					if (!closed) {
						errWithStackTrace(e);
					}
				}
			}
		} catch (Exception e) {

			errWithStackTrace(e);
		} finally {
			closeAllConnections();
		}
	}

	private ActiveConnection openConnection(Endpoint clientEndpoint) throws Exception {
		InetSocketAddress serverAddr = listen_info.getServer().getAddress();
		UDPSocketEndpoint serverEndpoint = new UDPSocketEndpoint(serverAddr);
		try {

			DuplexAsync duplex = DuplexFactory.createDuplexAsync(clientEndpoint, serverEndpoint,
					listen_info.getServer().getEncoder());
			duplex.start();
			int duplexHash = DuplexManager.getInstance().registerDuplex(duplex);
			return new ActiveConnection(duplex, serverEndpoint, duplexHash);
		} catch (Exception e) {

			serverEndpoint.close();
			throw e;
		}
	}

	public void close() throws Exception {
		synchronized (connectionsLock) {
			closed = true;
		}
		idleChecker.shutdownNow();
		closeAllConnections();
		listen_socket.close();
	}

	/**
	 * activeConnections は accept ループのスレッドと close() を呼ぶスレッドの両方から触るので、
	 * connectionsLock の中でだけ読み書きする。接続を閉じる処理は時間がかかりうるため、閉じる対象をロックの中で取り出し、ロックの外で閉じる。
	 */
	private void registerConnection(InetSocketAddress clientAddr, ActiveConnection connection) {
		List<Map.Entry<InetSocketAddress, ActiveConnection>> toClose = new ArrayList<>();
		synchronized (connectionsLock) {
			if (closed) {

				// close() が先に走っていたら、登録せずに閉じる（closeAllConnections の後に残らないように）
				toClose.add(new AbstractMap.SimpleEntry<>(clientAddr, connection));
			} else {

				ActiveConnection oldConnection = activeConnections.remove(clientAddr);
				if (oldConnection != null) {

					toClose.add(new AbstractMap.SimpleEntry<>(clientAddr, oldConnection));
				}
				activeConnections.put(clientAddr, connection);
			}
		}
		closeConnections(toClose);
	}

	private void closeConnections(List<Map.Entry<InetSocketAddress, ActiveConnection>> connections) {
		for (Map.Entry<InetSocketAddress, ActiveConnection> entry : connections) {

			closeConnection(entry.getKey(), entry.getValue());
		}
	}

	private void closeIdleConnections() throws Exception {
		List<ActiveConnection> toClose = new ArrayList<>();
		synchronized (connectionsLock) {

			// 両方の表を connectionsLock の中で更新する。同じアドレスの新しい接続が登録される前に、古い登録を外すため
			for (InetSocketAddress clientAddr : listen_socket.removeIdleConnections(idleTimeoutNanos)) {

				ActiveConnection connection = activeConnections.remove(clientAddr);
				if (connection != null) {

					toClose.add(connection);
				}
			}
		}
		for (ActiveConnection connection : toClose) {

			closeDuplexAndServerEndpoint(connection);
		}
	}

	private void checkIdleConnections() {
		try {

			closeIdleConnections();
		} catch (Exception e) {

			errWithStackTrace(e);
		}
	}

	private void closeConnection(InetSocketAddress clientAddr, ActiveConnection connection) {
		closeDuplexAndServerEndpoint(connection);
		try {

			listen_socket.removeConnection(clientAddr);
		} catch (Exception e) {

			errWithStackTrace(e);
		}
	}

	private void closeDuplexAndServerEndpoint(ActiveConnection connection) {
		try {

			connection.duplex.close();
		} catch (Exception e) {

			errWithStackTrace(e);
		}
		try {

			connection.serverEndpoint.close();
		} catch (Exception e) {

			errWithStackTrace(e);
		}
		try {

			DuplexManager.getInstance().removeDuplex(connection.duplexHash);
		} catch (Exception e) {

			errWithStackTrace(e);
		}
	}

	private void closeAllConnections() {
		List<Map.Entry<InetSocketAddress, ActiveConnection>> toClose;
		synchronized (connectionsLock) {
			toClose = new ArrayList<>(activeConnections.entrySet());
			activeConnections.clear();
		}
		closeConnections(toClose);
	}
}
