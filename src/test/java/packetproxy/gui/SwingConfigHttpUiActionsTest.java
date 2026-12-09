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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

public class SwingConfigHttpUiActionsTest {

	/** GUIMain を開かずに、確認処理がどのスレッドで動いたかだけを記録する。 */
	private static class RecordingUiActions extends SwingConfigHttpUiActions {

		final List<Boolean> calledOnEdt = new CopyOnWriteArrayList<>();
		private final boolean answer;

		RecordingUiActions(boolean answer) {
			this.answer = answer;
		}

		@Override
		boolean confirmOverwriteConfigInternal() {
			calledOnEdt.add(SwingUtilities.isEventDispatchThread());
			return answer;
		}
	}

	@Test
	public void confirmOverwriteConfig_fromWorkerThread_runsOnEdtAndReturnsAnswer() {
		var uiActions = new RecordingUiActions(true);

		var result = uiActions.confirmOverwriteConfig();

		assertEquals(List.of(true, List.of(true)), List.of(result, uiActions.calledOnEdt));
	}

	@Test
	public void confirmOverwriteConfig_fromEdt_runsDirectly() throws Exception {
		var uiActions = new RecordingUiActions(false);
		var result = new AtomicBoolean(true);

		SwingUtilities.invokeAndWait(() -> result.set(uiActions.confirmOverwriteConfig()));

		assertEquals(List.of(false, List.of(true)), List.of(result.get(), uiActions.calledOnEdt));
	}

	@Test
	public void confirmOverwriteConfig_wrapsCheckedExceptionWithoutInvocationTargetException() {
		var failure = new Exception("dialog failed");
		var uiActions = new SwingConfigHttpUiActions() {

			@Override
			boolean confirmOverwriteConfigInternal() throws Exception {
				throw failure;
			}
		};

		var thrown = assertThrows(IllegalStateException.class, uiActions::confirmOverwriteConfig);

		assertSame(failure, thrown.getCause());
	}
}
