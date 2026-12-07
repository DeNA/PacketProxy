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
package packetproxy.extensions.mcp.tools

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class HttpHeaderEditTest {
  private val request = "GET /hello HTTP/1.1\r\nHost: example.com\r\n\r\n"

  @Test
  fun addHttpHeader_addsOnlyTheHeaderLine() {
    val result = addHttpHeader(request, "X-Test", "1", false)

    assertThat(result).isEqualTo("GET /hello HTTP/1.1\r\nHost: example.com\r\nX-Test: 1\r\n\r\n")
    assertThat(result.length).isEqualTo(request.length + "X-Test: 1\r\n".length)
  }

  @Test
  fun addHttpHeader_keepsTheBody() {
    val withBody = "POST / HTTP/1.1\r\nContent-Length: 4\r\n\r\nbody"

    val result = addHttpHeader(withBody, "X-Test", "1", true)

    assertThat(result).isEqualTo("POST / HTTP/1.1\r\nContent-Length: 4\r\nX-Test: 1\r\n\r\nbody")
  }

  @Test
  fun addHttpHeader_replacesExistingHeaderWhenDuplicatesAreNotAllowed() {
    val result = addHttpHeader(request, "host", "other.example", false)

    assertThat(result).isEqualTo("GET /hello HTTP/1.1\r\nhost: other.example\r\n\r\n")
  }

  @Test
  fun addHttpHeader_leavesDataWithoutHeaderSeparatorAsIs() {
    assertThat(addHttpHeader("not http", "X-Test", "1", false)).isEqualTo("not http")
  }
}
