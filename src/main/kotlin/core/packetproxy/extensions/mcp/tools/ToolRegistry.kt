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

import com.google.gson.JsonArray
import com.google.gson.JsonObject

class ToolRegistry {

  private val tools = HashMap<String, MCPTool>()

  init {
    registerDefaultTools()
  }

  private fun registerDefaultTools() {
    // 基本的なツールを登録
    registerTool(HistoryTool())
    registerTool(PacketDetailTool())
    registerTool(LogTool())
    registerTool(ConfigTool())
    registerTool(UpdateConfigTool())
    registerTool(RestoreConfigTool())
    registerTool(ResendPacketTool())
    registerTool(BulkSendTool())
    registerTool(VulCheckHelperTool())
    registerTool(JobStatusTool())
  }

  fun registerTool(tool: MCPTool) {
    tools[tool.name] = tool
  }

  fun getToolsList(): JsonArray {
    val toolsArray = JsonArray()

    for (tool in tools.values) {
      val toolInfo = JsonObject()
      toolInfo.addProperty("name", tool.name)
      toolInfo.addProperty("description", tool.description)

      val inputSchema = JsonObject()
      inputSchema.addProperty("type", "object")
      inputSchema.add("properties", tool.inputSchema)

      toolInfo.add("inputSchema", inputSchema)
      toolsArray.add(toolInfo)
    }

    return toolsArray
  }

  @Throws(Exception::class)
  fun callTool(toolName: String, arguments: JsonObject): JsonObject {
    val tool = tools[toolName] ?: throw Exception("Unknown tool: $toolName")

    val toolResult = tool.call(arguments)

    // MCP仕様に準拠した応答形式に変換
    val mcpResponse = JsonObject()

    // content配列を作成 (必須)
    val content = JsonArray()
    val textContent = JsonObject()
    textContent.addProperty("type", "text")
    textContent.addProperty("text", toolResult.toString())
    content.add(textContent)

    mcpResponse.add("content", content)
    mcpResponse.addProperty("isError", false)

    // 元の結果をstructuredContentとして保持（オプション）
    mcpResponse.add("structuredContent", toolResult)

    return mcpResponse
  }
}
