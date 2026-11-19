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
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import packetproxy.common.Endpoint;
import packetproxy.common.UDPServerSocket;
import packetproxy.common.UDPSocketEndpoint;
import packetproxy.model.ListenPort;

public class ProxyUDPForward extends Proxy {

	private static final int MAX_ACTIVE_CONNECTIONS = 256;
	private ListenPort listen_info;
	private UDPServerSocket listen_socket;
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
		this.listen_info = listen_info;
		listen_socket = new UDPServerSocket(listen_info.getPort());
	}

	@Override
	public void run() {
		try {

			while (!closed) {
				try {

					Endpoint client_endpoint = listen_socket.accept();
					log("accept");

					InetSocketAddress clientAddr = client_endpoint.getAddress();
					InetSocketAddress serverAddr = listen_info.getServer().getAddress();
					UDPSocketEndpoint server_endpoint = new UDPSocketEndpoint(serverAddr);

					DuplexAsync duplex = DuplexFactory.createDuplexAsync(client_endpoint, server_endpoint,
							listen_info.getServer().getEncoder());
					duplex.start();
					int duplexHash = DuplexManager.getInstance().registerDuplex(duplex);

					registerConnection(clientAddr, new ActiveConnection(duplex, server_endpoint, duplexHash));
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

	public void close() throws Exception {
		synchronized (connectionsLock) {
			closed = true;
		}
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
				Iterator<Map.Entry<InetSocketAddress, ActiveConnection>> i = activeConnections.entrySet().iterator();
				while (activeConnections.size() > MAX_ACTIVE_CONNECTIONS && i.hasNext()) {
					Map.Entry<InetSocketAddress, ActiveConnection> oldest = i.next();
					toClose.add(new AbstractMap.SimpleEntry<>(oldest.getKey(), oldest.getValue()));
					i.remove();
				}
			}
		}
		closeConnections(toClose);
	}

	private void closeConnections(List<Map.Entry<InetSocketAddress, ActiveConnection>> connections) {
		for (Map.Entry<InetSocketAddress, ActiveConnection> entry : connections) {

			closeConnection(entry.getKey(), entry.getValue());
		}
	}

	private void closeConnection(InetSocketAddress clientAddr, ActiveConnection connection) {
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
		try {

			listen_socket.removeConnection(clientAddr);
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
