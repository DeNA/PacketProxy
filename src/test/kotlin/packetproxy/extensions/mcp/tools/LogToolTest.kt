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

import java.time.Instant
import java.util.Date
import java.util.TimeZone
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import packetproxy.util.Logging

class LogToolTest {
  @Test
  fun parseLogLine_keepsWholeMessage() {
    val line = Logging.formatString("MCP Server started")

    val entry = LogTool().parseLogLine(line)

    assertThat(entry).isNotNull
    assertThat(entry!!.message).isEqualTo("MCP Server started")
  }

  @Test
  fun parseSince_readsZAsUtc() {
    assertThat(LogTool().parseSince("2025-01-15T00:00:00Z"))
      .isEqualTo(Instant.parse("2025-01-15T00:00:00Z"))
  }

  @Test
  fun parseSince_readsOffsetAsThatInstant() {
    assertThat(LogTool().parseSince("2025-01-15T09:00:00+09:00"))
      .isEqualTo(Instant.parse("2025-01-15T00:00:00Z"))
  }

  @Test
  fun parseSince_readsValueWithoutZoneAsLocalTime() {
    withDefaultTimeZone("Asia/Tokyo") {
      assertThat(LogTool().parseSince("2025-01-15T00:00:00"))
        .isEqualTo(Instant.parse("2025-01-14T15:00:00Z"))
    }
  }

  @Test
  fun formatTimestamp_writesUtcWithZ() {
    withDefaultTimeZone("Asia/Tokyo") {
      assertThat(LogTool().formatTimestamp(Date.from(Instant.parse("2025-01-15T00:00:00Z"))))
        .isEqualTo("2025-01-15T00:00:00Z")
    }
  }

  private fun withDefaultTimeZone(id: String, block: () -> Unit) {
    val saved = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone(id))
    try {
      block()
    } finally {
      TimeZone.setDefault(saved)
    }
  }
}
