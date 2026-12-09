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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import packetproxy.model.Database;
import packetproxy.model.ListenPort;
import packetproxy.model.ListenPorts;
import packetproxy.model.Modification;
import packetproxy.model.Modifications;
import packetproxy.model.SSLPassThrough;
import packetproxy.model.SSLPassThroughs;
import packetproxy.model.Server;
import packetproxy.model.Servers;

public class ConfigIOTest {

	// 各モデルは getInstance() の static シングルトンなので、instance フィールドにモックを入れて実 DB に触れないようにする
	private static final Class<?>[] SINGLETONS = {Database.class, ListenPorts.class, Servers.class, Modifications.class,
			SSLPassThroughs.class};

	private final Map<Class<?>, Object> savedInstances = new HashMap<>();

	private Database database;
	private ListenPorts listenPorts;
	private Servers servers;
	private Modifications modifications;
	private SSLPassThroughs sslPassThroughs;

	@BeforeEach
	public void setUp() throws Exception {
		for (Class<?> clazz : SINGLETONS) {

			savedInstances.put(clazz, instanceField(clazz).get(null));
		}

		database = installMock(Database.class);
		listenPorts = installMock(ListenPorts.class);
		servers = installMock(Servers.class);
		modifications = installMock(Modifications.class);
		sslPassThroughs = installMock(SSLPassThroughs.class);
	}

	@AfterEach
	public void tearDown() throws Exception {
		for (Class<?> clazz : SINGLETONS) {

			instanceField(clazz).set(null, savedInstances.get(clazz));
		}
	}

	@Test
	public void setOptions_rejectsJsonMissingListWithoutDroppingConfigs() {
		var json = "{\"listenPorts\":[],\"servers\":[],\"modifications\":[]}";

		assertThrows(IllegalArgumentException.class, () -> new ConfigIO().setOptions(json));

		verifyNoInteractions(database, listenPorts, servers, modifications, sslPassThroughs);
	}

	@Test
	public void setOptions_dropsConfigsThenCreatesEachEntry() throws Exception {
		var json = "{\"listenPorts\":[{}],\"servers\":[{}],\"modifications\":[{}],\"sslPassThroughs\":[{}]}";

		new ConfigIO().setOptions(json);

		var order = inOrder(database, listenPorts, servers, modifications, sslPassThroughs);
		order.verify(database).dropConfigs();
		order.verify(listenPorts).create(any(ListenPort.class));
		order.verify(servers).create(any(Server.class));
		order.verify(modifications).create(any(Modification.class));
		order.verify(sslPassThroughs).create(any(SSLPassThrough.class));
		verifyNoMoreInteractions(database, listenPorts, servers, modifications, sslPassThroughs);
	}

	private static <T> T installMock(Class<T> clazz) throws Exception {
		T instance = mock(clazz);
		instanceField(clazz).set(null, instance);
		return instance;
	}

	private static Field instanceField(Class<?> clazz) throws Exception {
		Field field = clazz.getDeclaredField("instance");
		field.setAccessible(true);
		return field;
	}
}
