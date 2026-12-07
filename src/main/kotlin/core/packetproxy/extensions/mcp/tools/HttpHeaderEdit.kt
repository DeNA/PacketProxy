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

import java.util.regex.Pattern

/**
 * HTTP のヘッダー部に `name: value` を足す。ヘッダー部と本文の区切り（空行）が無いデータはそのまま返す。
 *
 * allowDuplicateHeaders が false で同じ名前のヘッダーがあれば、足さずに最初の1つの値を置き換える。
 */
internal fun addHttpHeader(
  data: String,
  name: String,
  value: String,
  allowDuplicateHeaders: Boolean,
): String {
  val headerEnd = data.indexOf("\r\n\r\n")
  if (headerEnd < 0) {
    return data
  }

  val headers = data.substring(0, headerEnd)
  // 区切りの空行から後ろ。ヘッダー部の最後の行の CRLF もここに含まれる
  val rest = data.substring(headerEnd)

  if (!allowDuplicateHeaders) {
    val regex = Pattern.compile("(?i)" + Pattern.quote(name) + ":\\s*[^\r\n]*")
    val matcher = regex.matcher(headers)
    if (matcher.find()) {
      return matcher.replaceFirst("$name: $value") + rest
    }
  }

  return "$headers\r\n$name: $value$rest"
}
