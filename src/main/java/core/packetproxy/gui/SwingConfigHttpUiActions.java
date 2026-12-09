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
package packetproxy.gui;

import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import packetproxy.common.ConfigHttpUiActions;
import packetproxy.common.I18nString;

public class SwingConfigHttpUiActions implements ConfigHttpUiActions {

	/** NanoHTTPD のワーカースレッドから呼ばれるので、Swing の操作は EDT に移して結果を待つ。 */
	@Override
	public boolean confirmOverwriteConfig() {
		if (SwingUtilities.isEventDispatchThread()) {

			return confirmOnEdt();
		}
		var result = new AtomicBoolean();
		try {

			SwingUtilities.invokeAndWait(() -> result.set(confirmOnEdt()));
		} catch (InvocationTargetException e) {

			var cause = e.getCause();
			if (cause instanceof RuntimeException runtimeException) {

				throw runtimeException;
			}
			if (cause instanceof Error error) {

				throw error;
			}
			throw new IllegalStateException(cause);
		} catch (InterruptedException e) {

			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
		return result.get();
	}

	private boolean confirmOnEdt() {
		try {
			return confirmOverwriteConfigInternal();
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	/** EDT で呼ばれる。 */
	boolean confirmOverwriteConfigInternal() throws Exception {
		var main = GUIMain.getInstance();
		main.setAlwaysOnTop(true);
		try {
			main.setVisible(true);
			main.getTabbedPane().setSelectedIndex(GUIMain.Panes.OPTIONS.ordinal());
			int option = JOptionPane.showConfirmDialog(main, I18nString.get("Do you want to overwrite config?"),
					I18nString.get("Loading config"), JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
			return option == JOptionPane.YES_OPTION;
		} finally {
			main.setAlwaysOnTop(false);
		}
	}
}
