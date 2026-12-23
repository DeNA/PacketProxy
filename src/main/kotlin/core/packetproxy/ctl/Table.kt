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
package packetproxy.ctl

/**
 * Plain-text table. Columns are separated by two spaces, the columns in [rightAligned] are
 * right-aligned, and the last column is never padded so that no line ends with spaces.
 */
internal class Table(private val headers: List<String>, private val rightAligned: Set<Int>) {
  private val rows = mutableListOf<List<String>>()

  fun addRow(cells: List<String>) {
    rows.add(cells.map(::neutralizeControls))
  }

  fun render(): String {
    val lines = listOf(headers) + rows
    val widths = headers.indices.map { column -> lines.maxOf { width(it[column]) } }
    return lines.joinToString(separator = "") { formatLine(it, widths) + "\n" }
  }

  private fun formatLine(cells: List<String>, widths: List<Int>): String {
    val last = cells.lastIndex
    return cells.indices.joinToString(separator = "  ") { column ->
      val cell = cells[column]
      val padding = " ".repeat(widths[column] - width(cell))
      when (column) {
        in rightAligned -> padding + cell
        last -> cell
        else -> cell + padding
      }
    }
  }

  private fun width(text: String): Int = text.codePointCount(0, text.length)
}

/**
 * Replaces C0 controls, DEL and C1 controls with '?'. Captured traffic is untrusted, so a crafted
 * URL must not be able to send escape sequences to the terminal.
 */
internal fun neutralizeControls(text: String): String =
  buildString(text.length) {
    for (ch in text) {
      append(if (ch.code < 0x20 || ch.code in 0x7F..0x9F) '?' else ch)
    }
  }
