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

import com.google.gson.Gson;
import packetproxy.model.*;

/** リモート設定 JSON を DB に反映する。 */
public class ConfigSettingsWriter {

	/**
	 * @throws IllegalArgumentException
	 *             必須の配列が欠けている場合（DB は変更しない）
	 */
	public void applyFromJson(String json) throws Exception {
		var daoHub = new Gson().fromJson(json, ConfigDaoHub.class);

		// 4つの配列が揃っていないまま dropConfigs() すると、作り直せずに設定が全部消えるので先に断る
		if (daoHub == null || daoHub.listenPortList == null || daoHub.serverList == null
				|| daoHub.modificationList == null || daoHub.sslPassThroughList == null) {

			throw new IllegalArgumentException("config JSON is missing required lists");
		}

		Database.getInstance().dropConfigs();

		for (ListenPort listenPort : daoHub.listenPortList) {

			ListenPorts.getInstance().create(listenPort);
		}
		for (Server server : daoHub.serverList) {

			Servers.getInstance().create(server);
		}
		for (Modification mod : daoHub.modificationList) {

			Modifications.getInstance().create(mod);
		}
		for (SSLPassThrough passThrough : daoHub.sslPassThroughList) {

			SSLPassThroughs.getInstance().create(passThrough);
		}
	}
}
