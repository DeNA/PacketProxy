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

import com.google.gson.JsonObject

interface MCPTool {
  /** ツール名 */
  val name: String

  /** ツールの説明 */
  val description: String

  /** 入力スキーマ (JSON Schema properties形式) */
  val inputSchema: JsonObject

  /** ツールを実行 */
  @Throws(Exception::class) fun call(arguments: JsonObject): JsonObject
}
