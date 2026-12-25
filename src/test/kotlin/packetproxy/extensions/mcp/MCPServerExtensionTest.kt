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
package packetproxy.extensions.mcp

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class MCPServerExtensionTest {
  private fun reject(
    method: String = "POST",
    host: String? = "localhost:8765",
    origin: String? = null,
    contentType: String? = "application/json",
  ) = MCPServerExtension.rejectReason(method, host, origin, contentType)?.first

  @Test
  fun rejectReason_acceptsBridgeRequest() {
    assertThat(reject()).isNull()
    assertThat(reject(host = "127.0.0.1:8765")).isNull()
    assertThat(reject(host = "[::1]:8765")).isNull()
    assertThat(reject(contentType = "application/json; charset=utf-8")).isNull()
  }

  @Test
  fun rejectReason_rejectsBrowserRequests() {
    assertThat(reject(origin = "https://evil.example")).isEqualTo(403)
    assertThat(reject(origin = "null")).isEqualTo(403)
    assertThat(reject(contentType = "text/plain")).isEqualTo(415)
    assertThat(reject(method = "OPTIONS")).isEqualTo(405)
  }

  @Test
  fun rejectReason_rejectsNonLocalHost() {
    assertThat(reject(host = "evil.example:8765")).isEqualTo(403)
    assertThat(reject(host = "localhost.evil.example")).isEqualTo(403)
    assertThat(reject(host = null)).isEqualTo(403)
  }
}
