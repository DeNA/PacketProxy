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

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import packetproxy.util.Logging.log

class ConfigTool : AuthenticatedMCPTool() {

  private val gson = Gson()

  override val name: String = "get_config"

  override val description: String = "Get PacketProxy configuration settings"

  override val inputSchema: JsonObject
    get() {
      val schema = JsonObject()

      val categoriesProp = JsonObject()
      categoriesProp.addProperty("type", "array")
      categoriesProp.addProperty("description", "Categories to retrieve (empty for all)")

      val itemsProp = JsonObject()
      itemsProp.addProperty("type", "string")
      val enumValues = JsonArray()
      enumValues.add("listenPorts")
      enumValues.add("servers")
      enumValues.add("modifications")
      enumValues.add("sslPassThroughs")
      enumValues.add("resolutions")
      enumValues.add("interceptOptions")
      enumValues.add("clientCertificates")
      enumValues.add("generalConfigs")
      enumValues.add("extensions")
      enumValues.add("filters")
      enumValues.add("openVPNForwardPorts")
      enumValues.add("charSets")
      itemsProp.add("enum", enumValues)
      categoriesProp.add("items", itemsProp)

      schema.add("categories", categoriesProp)

      return addAccessTokenToSchema(schema)
    }

  @Throws(Exception::class)
  override fun executeAuthenticated(arguments: JsonObject): JsonObject {
    log("ConfigTool called with arguments: " + getSafeArgumentsString(arguments))

    try {
      // HTTP APIで設定を取得
      val configJson = getConfigFromHttpApi()

      // categoriesでフィルタリングが指定されている場合はフィルタリングを適用
      val allConfig: JsonObject? = gson.fromJson(configJson, JsonObject::class.java)
      val filteredConfig = filterByCategories(allConfig, arguments)

      val content = JsonObject()
      content.addProperty("type", "text")
      content.addProperty("text", gson.toJson(filteredConfig))

      val contentArray = JsonArray()
      contentArray.add(content)

      val mcpResult = JsonObject()
      mcpResult.add("content", contentArray)

      log("ConfigTool returning configuration from HTTP API")
      return mcpResult
    } catch (e: Exception) {
      log("ConfigTool error: " + e.message)
      throw Exception("Failed to get configuration: " + e.message)
    }
  }

  @Throws(Exception::class)
  private fun getConfigFromHttpApi(): String {
    // 設定済みAccessTokenを取得（HTTPリクエスト用）
    val accessToken = getConfiguredAccessToken()

    // HTTP GETリクエスト
    val url = URI("http://localhost:32349/config").toURL()
    val conn = url.openConnection() as HttpURLConnection
    conn.requestMethod = "GET"
    conn.setRequestProperty("Authorization", accessToken)
    conn.connectTimeout = 5000
    conn.readTimeout = 10000

    val responseCode = conn.responseCode
    if (responseCode != 200) {
      throw Exception(
        "HTTP API returned status: $responseCode. Check if config sharing is enabled."
      )
    }

    // レスポンスを読み取り
    val reader = BufferedReader(InputStreamReader(conn.inputStream))
    val response = StringBuilder()
    var line: String?
    while (reader.readLine().also { line = it } != null) {
      response.append(line)
    }
    reader.close()
    conn.disconnect()

    return response.toString()
  }

  private fun filterByCategories(config: JsonObject?, arguments: JsonObject): JsonObject? {
    if (!arguments.has("categories")) {
      return config // カテゴリ指定がない場合は全て返す
    }

    val categories = arguments.getAsJsonArray("categories")
    if (categories.size() == 0) {
      return config // 空の場合は全て返す
    }

    val filtered = JsonObject()
    for (i in 0 until categories.size()) {
      val category = categories.get(i).asString
      if (config!!.has(category)) {
        filtered.add(category, config.get(category))
      }
    }

    return filtered
  }
}
