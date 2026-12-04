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

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.PrintWriter
import java.util.function.Consumer
import packetproxy.extensions.mcp.tools.ToolRegistry
import packetproxy.util.Logging.log

class MCPServer(private val logger: Consumer<String>) {

  private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
  private val toolRegistry: ToolRegistry = ToolRegistry()
  private var running = false
  private val reader: BufferedReader = BufferedReader(InputStreamReader(System.`in`))
  private val writer: PrintWriter = PrintWriter(System.out, true)

  @Throws(IOException::class)
  fun run() {
    running = true
    logger.accept("MCP Server listening on stdin/stdout")

    while (running) {
      try {
        var line: String? = reader.readLine()
        if (line == null) {
          break // EOF
        }

        line = line.trim { it <= ' ' }
        if (line.isEmpty()) {
          continue
        }

        logger.accept("Received: $line")
        processRequest(line)
      } catch (e: Exception) {
        logger.accept("Error processing request: " + e.message)
        log("MCP Server error: " + e.message)
        e.printStackTrace()
      }
    }
  }

  fun stop() {
    running = false
    // Don't close System.in/System.out streams as they are global
    // Just mark as stopped - the run() loop will break on next read
  }

  @Throws(Exception::class)
  fun processTestRequest(request: JsonObject): JsonObject {
    val method = request.get("method").asString
    val id: JsonElement? = request.get("id")
    val params = if (request.has("params")) request.getAsJsonObject("params") else JsonObject()

    val response = JsonObject()
    response.addProperty("jsonrpc", "2.0")
    // Always ensure ID is present - use original request ID or default
    if (id != null && !id.isJsonNull) {
      response.add("id", id)
    } else {
      // If no valid ID in request, use default ID
      response.addProperty("id", 0)
    }

    try {
      val result = handleMethod(method, params)
      response.add("result", result)
    } catch (e: Exception) {
      val error = JsonObject()
      error.addProperty("code", -32603)
      error.addProperty("message", "Internal error: " + e.message)
      response.add("error", error)
      // Don't throw exception - return error response instead
      logger.accept("Method error: " + e.message)
    }

    return response
  }

  private fun processRequest(requestLine: String) {
    try {
      val request = JsonParser.parseString(requestLine).asJsonObject

      val method = request.get("method").asString
      val id: JsonElement? = request.get("id")
      val params = if (request.has("params")) request.getAsJsonObject("params") else JsonObject()

      val response = JsonObject()
      response.addProperty("jsonrpc", "2.0")
      // Always ensure ID is present - use original request ID or default
      if (id != null && !id.isJsonNull) {
        response.add("id", id)
      } else {
        // If no valid ID in request, use default ID
        response.addProperty("id", 0)
      }

      try {
        val result = handleMethod(method, params)
        response.add("result", result)
      } catch (e: Exception) {
        val error = JsonObject()
        error.addProperty("code", -32603)
        error.addProperty("message", "Internal error: " + e.message)
        response.add("error", error)
        logger.accept("Method error: " + e.message)
      }

      val responseString = gson.toJson(response)
      writer.println(responseString)
      logger.accept("Sent: $responseString")
    } catch (e: Exception) {
      // Invalid JSON request
      val errorResponse = JsonObject()
      errorResponse.addProperty("jsonrpc", "2.0")

      // Try to extract ID from the malformed request if possible
      var requestId: JsonElement? = null
      try {
        val partialRequest = JsonParser.parseString(requestLine).asJsonObject
        if (partialRequest.has("id")) {
          requestId = partialRequest.get("id")
        }
      } catch (parseError: Exception) {
        // If we can't parse at all, use null ID
      }
      errorResponse.add("id", requestId)

      val error = JsonObject()
      error.addProperty("code", -32700)
      error.addProperty("message", "Parse error")
      errorResponse.add("error", error)

      writer.println(gson.toJson(errorResponse))
      logger.accept("Parse error: " + e.message)
    }
  }

  @Throws(Exception::class)
  private fun handleMethod(method: String, params: JsonObject): JsonObject {
    return when (method) {
      "initialize" -> handleInitialize()
      "tools/list" -> handleToolsList()
      "tools/call" -> handleToolsCall(params)
      "resources/list" -> handleResourcesList()
      "resources/templates/list" -> handleResourcesTemplatesList()
      "prompts/list" -> handlePromptsList()
      else -> throw Exception("Unknown method: $method")
    }
  }

  private fun handleInitialize(): JsonObject {
    val result = JsonObject()

    val capabilities = JsonObject()
    val tools = JsonObject()
    tools.addProperty("listChanged", true)
    capabilities.add("tools", tools)

    val serverInfo = JsonObject()
    serverInfo.addProperty("name", "PacketProxy MCP Server")
    serverInfo.addProperty("version", "1.0.0")

    result.add("capabilities", capabilities)
    result.addProperty("protocolVersion", "2024-11-05")
    result.add("serverInfo", serverInfo)

    logger.accept("Client initialized")
    return result
  }

  private fun handleToolsList(): JsonObject {
    val result = JsonObject()
    result.add("tools", toolRegistry.getToolsList())
    return result
  }

  @Throws(Exception::class)
  private fun handleToolsCall(params: JsonObject): JsonObject {
    if (!params.has("name")) {
      throw Exception("Tool name is required")
    }

    val toolName = params.get("name").asString
    val arguments =
      if (params.has("arguments")) params.getAsJsonObject("arguments") else JsonObject()

    return toolRegistry.callTool(toolName, arguments)
  }

  private fun handleResourcesList(): JsonObject {
    val result = JsonObject()
    val resources = arrayOf<JsonObject>()
    result.add("resources", gson.toJsonTree(resources))
    return result
  }

  private fun handleResourcesTemplatesList(): JsonObject {
    val result = JsonObject()
    val resourceTemplates = arrayOf<JsonObject>()
    result.add("resourceTemplates", gson.toJsonTree(resourceTemplates))
    return result
  }

  private fun handlePromptsList(): JsonObject {
    val result = JsonObject()
    val prompts = arrayOf<JsonObject>()
    result.add("prompts", gson.toJsonTree(prompts))
    return result
  }
}
