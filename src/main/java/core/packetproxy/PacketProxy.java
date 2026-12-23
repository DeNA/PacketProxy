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

import java.io.File;
import java.sql.SQLException;
import javax.swing.*;
import packetproxy.api.ServerMode;
import packetproxy.common.I18nString;
import packetproxy.common.Utils;
import packetproxy.gui.GUIMain;
import packetproxy.gui.Splash;
import packetproxy.gulp.GulpTerminal;
import packetproxy.model.Database;
import packetproxy.util.Logging;

public class PacketProxy {
	private static final int DEFAULT_API_PORT = 32351;

	public GUIMain gui;
	public ListenPortManager listenPortManager;

	public PacketProxy() throws Exception {
	}

	public static void main(String[] args) throws Exception {
		// バイナリへの引数の解釈とセット
		String gulpMode = getOption("--gulp", args);
		String serverMode = getOption("--server", args);
		String settingsJson = getOption("--settings-json", args);
		if (serverMode != null && gulpMode != null) {
			System.err.println("--server cannot be used with --gulp");
			System.exit(1);
		}
		int apiPort = serverMode != null ? parseApiPort(getOption("--api-port", args)) : 0;
		if (serverMode != null) {
			// Logging が生成する Swing コンポーネントで表示環境を要求しないよう、ヘッドレスで動かす
			System.setProperty("java.awt.headless", "true");
		}
		AppInitializer.setArgs(gulpMode != null, settingsJson, serverMode != null);
		AppInitializer.initCore();

		if (serverMode != null) {
			ServerMode.run(apiPort);
			return;
		}

		if (gulpMode != null) {
			try {
				AppInitializer.initGulp();
				AppInitializer.initComponents();
			} catch (Exception e) {
				Logging.errWithStackTrace(e);
				System.exit(1);
			}

			Logging.log("Gulp Mode: " + settingsJson);
			GulpTerminal.run(settingsJson, gulpMode);
			System.exit(0);
		}

		if (!Utils.supportedJava()) {
			JOptionPane.showMessageDialog(null, I18nString.get("PacketProxy can be executed with JDK17 or later"),
					I18nString.get("Error"), JOptionPane.ERROR_MESSAGE);
			return;
		}

		Splash splash = new Splash();
		splash.show();

		while (true) {
			try {
				PacketProxy proxy = new PacketProxy();
				proxy.start();
			} catch (SQLException e) {
				int option = JOptionPane.showConfirmDialog(null,
						I18nString.get("Database read error.\nDelete the database and reboot?"),
						I18nString.get("Database error"), JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
				if (option == JOptionPane.YES_OPTION) {
					try {
						File resource = new File((Database.getInstance()).getDatabasePath().toString());
						if (resource.exists()) {
							resource.delete();
						}
					} catch (Exception e2) {
						Logging.errWithStackTrace(e2);
					}
					continue;
				}
			} catch (Exception e) {
				Logging.errWithStackTrace(e);
			}
			break;
		}
		splash.close();
	}

	/**
	 * --api-port の値を解釈する。省略時は既定の番号を返す
	 *
	 * @param value
	 *            --api-port の=以降の文字列。省略された場合はnull
	 * @return 1〜65535の番号。範囲外や整数でない場合は標準エラー出力に出して終了する
	 */
	private static int parseApiPort(String value) {
		if (value == null) {
			return DEFAULT_API_PORT;
		}

		try {
			int port = Integer.parseInt(value);
			if (port >= 1 && port <= 65535) {
				return port;
			}
		} catch (NumberFormatException e) {
			// 整数でない場合は下の共通の終了処理へ進む
		}
		System.err.println("--api-port must be an integer from 1 to 65535: " + value);
		System.exit(1);
		return DEFAULT_API_PORT;
	}

	/**
	 * バイナリに渡される引数を解釈する
	 *
	 * @param option
	 *            取得したいオプションの文字列（末尾に=を含まない）
	 * @param args
	 *            対象の引数の配列
	 * @return 存在しない場合はnull, 存在する場合、最初の出現に対しての=以降の文字列（=が含まれない場合や=以降が存在しない場合は空文字）
	 */
	private static String getOption(String option, String[] args) {
		String addedOption = option + "=";

		for (String arg : args) {
			if (arg.equals(option))
				return "";
			if (arg.startsWith(addedOption))
				return arg.substring(addedOption.length());
		}
		return null;
	}

	public void start() throws Exception {
		startGUI();
		AppInitializer.initComponents();
	}

	private void startGUI() throws Exception {
		gui = GUIMain.getInstance();
		gui.setVisible(true);
	}
}
