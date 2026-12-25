/*
 * Copyright 2026 DeNA Co., Ltd.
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Method;
import fi.iki.elonen.NanoHTTPD.Response;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import packetproxy.model.Database;
import packetproxy.model.ListenPort;
import packetproxy.model.ListenPorts;
import packetproxy.model.Modification;
import packetproxy.model.Modifications;
import packetproxy.model.SSLPassThrough;
import packetproxy.model.SSLPassThroughs;
import packetproxy.model.Server;
import packetproxy.model.Servers;

public class ConfigHttpServerTest {

	private static final String TOKEN = "secret-token";

	private ConfigHttpUiActions uiActions;
	private ConfigSettingsWriter settingsWriter;
	private ConfigHttpServer server;

	@BeforeEach
	public void setUp() {
		uiActions = mock(ConfigHttpUiActions.class);
		settingsWriter = mock(ConfigSettingsWriter.class);
		server = new ConfigHttpServer("127.0.0.1", 0, TOKEN, uiActions, settingsWriter);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"wrong-token"})
	public void serve_rejectsUnauthorizedToken(String authorization) throws Exception {
		var session = mockSession(Method.POST, "/config", authorization, null);

		var response = server.serve(session);

		assertEquals(Response.Status.UNAUTHORIZED, response.getStatus());
		verify(uiActions, never()).confirmOverwriteConfig();
		verify(settingsWriter, never()).applyFromJson(anyString());
	}

	@Test
	public void serve_postConfig_rejectsWhenConfirmDenied() throws Exception {
		when(uiActions.confirmOverwriteConfig()).thenReturn(false);
		var session = mockSession(Method.POST, "/config", TOKEN, "{\"servers\":[]}");

		var response = server.serve(session);

		assertEquals(Response.Status.UNAUTHORIZED, response.getStatus());
		verify(uiActions).confirmOverwriteConfig();
		verify(settingsWriter, never()).applyFromJson(anyString());
	}

	@Test
	public void serve_postConfig_appliesJsonWhenConfirmAccepted() throws Exception {
		when(uiActions.confirmOverwriteConfig()).thenReturn(true);
		var postData = "{\"servers\":[]}";
		var session = mockSession(Method.POST, "/config", TOKEN, postData);

		var response = server.serve(session);

		assertEquals(Response.Status.OK, response.getStatus());
		assertEquals("application/json", response.getMimeType());
		assertEquals("{\"status\": \"ok\"}", readBody(response));
		verify(uiActions).confirmOverwriteConfig();
		verify(settingsWriter).applyFromJson(postData);
	}

	@Test
	public void serve_getConfig_returnsCurrentConfigAsJson(@TempDir Path tempDir) throws Exception {
		Database.getInstance().openAt(tempDir.resolve("resources.sqlite3").toString());

		// SSLPassThroughs は最初に生成されたときだけ既定の行を入れるので、先に生成してから空にする
		SSLPassThroughs.getInstance();
		Database.getInstance().dropConfigs();

		var removedServer = new Server("192.168.0.1", 8080, "UTF-8");
		Servers.getInstance().create(removedServer);
		var serverB = new Server("10.0.0.2", 8081, "UTF-8");
		Servers.getInstance().create(serverB);
		var serverA = new Server("10.0.0.1", 8082, "UTF-8");
		Servers.getInstance().create(serverA);
		Servers.getInstance().delete(removedServer);

		var portForServerA = new ListenPort(10080, ListenPort.TYPE.HTTP_PROXY);
		portForServerA.setServerId(serverA.getId());
		ListenPorts.getInstance().create(portForServerA);
		ListenPorts.getInstance().create(new ListenPort(10443, ListenPort.TYPE.FORWARDER));
		var portForMissingServer = new ListenPort(10022, ListenPort.TYPE.FORWARDER);
		portForMissingServer.setServerId(999);
		ListenPorts.getInstance().create(portForMissingServer);

		Modifications.getInstance().create(new Modification(Modification.Direction.CLIENT_REQUEST, "/old", "/new",
				Modification.Method.SIMPLE, serverB));
		Modifications.getInstance()
				.create(new Modification(Modification.Direction.ALL, "/all", "/any", Modification.Method.SIMPLE, null));

		SSLPassThroughs.getInstance().create(new SSLPassThrough("example.com", SSLPassThrough.ALL_PORTS));

		var expectedBody = """
				{
				  "listenPorts": [
				    {
				      "id": 1,
				      "enabled": false,
				      "ca_name": "PacketProxy CA",
				      "port": 10022,
				      "type": "FORWARDER",
				      "server_id": -1
				    },
				    {
				      "id": 2,
				      "enabled": false,
				      "ca_name": "PacketProxy CA",
				      "port": 10080,
				      "type": "HTTP_PROXY",
				      "server_id": 1
				    },
				    {
				      "id": 3,
				      "enabled": false,
				      "ca_name": "PacketProxy CA",
				      "port": 10443,
				      "type": "FORWARDER",
				      "server_id": 0
				    }
				  ],
				  "servers": [
				    {
				      "id": 1,
				      "ip": "10.0.0.1",
				      "port": 8082,
				      "encoder": "UTF-8",
				      "use_ssl": false,
				      "resolved_by_dns": false,
				      "resolved_by_dns6": false,
				      "http_proxy": false,
				      "comment": "",
				      "specifiedByHostName": false
				    },
				    {
				      "id": 2,
				      "ip": "10.0.0.2",
				      "port": 8081,
				      "encoder": "UTF-8",
				      "use_ssl": false,
				      "resolved_by_dns": false,
				      "resolved_by_dns6": false,
				      "http_proxy": false,
				      "comment": "",
				      "specifiedByHostName": false
				    }
				  ],
				  "modifications": [
				    {
				      "id": 1,
				      "enabled": false,
				      "server_id": 2,
				      "direction": "CLIENT_REQUEST",
				      "pattern": "/old",
				      "method": "SIMPLE",
				      "replaced": "/new"
				    },
				    {
				      "id": 2,
				      "enabled": false,
				      "server_id": -1,
				      "direction": "ALL",
				      "pattern": "/all",
				      "method": "SIMPLE",
				      "replaced": "/any"
				    }
				  ],
				  "sslPassThroughs": [
				    {
				      "id": 1,
				      "enabled": true,
				      "server_name": "example.com",
				      "listen_port": -1
				    }
				  ]
				}""";

		var response = server.serve(mockSession(Method.GET, "/config", TOKEN, null));

		assertEquals(Arrays.asList(Response.Status.OK, "text/html", "*", expectedBody),
				Arrays.asList(response.getStatus(), response.getMimeType(),
						response.getHeader("Access-Control-Allow-Origin"), readBody(response)));
	}

	@Test
	public void serve_getConfig_returnsInternalErrorWhenConfigCannotBeBuilt(@TempDir Path tempDir) throws Exception {
		Database.getInstance().openAt(tempDir.resolve("resources.sqlite3").toString());

		var modification = new Modification(Modification.Direction.ALL, "/all", "/any", Modification.Method.SIMPLE,
				null);
		modification.setServerId(999);
		Modifications.getInstance().create(modification);

		var response = server.serve(mockSession(Method.GET, "/config", TOKEN, null));

		assertEquals(Arrays.asList(Response.Status.INTERNAL_ERROR, "text/html", null, ""),
				Arrays.asList(response.getStatus(), response.getMimeType(),
						response.getHeader("Access-Control-Allow-Origin"), readBody(response)));
	}

	@Test
	public void serve_getConfig_rejectsUnauthorizedToken() throws Exception {
		var response = server.serve(mockSession(Method.GET, "/config", "wrong-token", null));

		assertEquals(Response.Status.UNAUTHORIZED, response.getStatus());
	}

	private static IHTTPSession mockSession(Method method, String uri, String authorization, String postData)
			throws Exception {
		var session = mock(IHTTPSession.class);
		when(session.getMethod()).thenReturn(method);
		when(session.getUri()).thenReturn(uri);
		Map<String, String> headers = new HashMap<>();
		if (authorization != null) {
			headers.put("authorization", authorization);
		}
		when(session.getHeaders()).thenReturn(Collections.unmodifiableMap(headers));
		if (postData != null) {
			doAnswer(invocation -> {
				Map<String, String> map = invocation.getArgument(0);
				map.put("postData", postData);
				return null;
			}).when(session).parseBody(any());
		}
		return session;
	}

	private static String readBody(Response response) throws Exception {
		InputStream data = response.getData();
		if (data == null) {
			return null;
		}
		return new String(data.readAllBytes(), StandardCharsets.UTF_8);
	}
}
