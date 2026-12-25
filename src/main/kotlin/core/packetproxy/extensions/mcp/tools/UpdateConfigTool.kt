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
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import packetproxy.util.Logging.log

class UpdateConfigTool : AuthenticatedMCPTool() {

  private val gson = Gson()
  private val timestampFormat =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
  private val backupIdFormat =
    DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS").withZone(ZoneOffset.UTC)

  override val name: String = "update_config"

  override val description: String =
    "Update PacketProxy configuration settings with complete configuration object. IMPORTANT: Requires a complete configuration object, not partial updates."

  override val inputSchema: JsonObject
    get() {
      val schema = JsonObject()

      val configJsonProp = JsonObject()
      configJsonProp.addProperty("type", "object")
      configJsonProp.addProperty(
        "description",
        "PacketProxyHub-compatible configuration JSON containing COMPLETE configuration object. Must include all required arrays: listenPorts, servers, modifications, sslPassThroughs (can be empty arrays). Partial configurations will cause null pointer errors. Recommended workflow: 1) Call get_config() first, 2) Modify specific fields in the returned object, 3) Pass the entire modified object here.",
      )
      schema.add("config_json", configJsonProp)

      val backupProp = JsonObject()
      backupProp.addProperty("type", "boolean")
      backupProp.addProperty(
        "description",
        "Create backup of existing configuration (default: true)",
      )
      backupProp.addProperty("default", true)
      schema.add("backup", backupProp)

      val suppressDialogProp = JsonObject()
      suppressDialogProp.addProperty("type", "boolean")
      suppressDialogProp.addProperty(
        "description",
        "Suppress confirmation dialog for configuration update (default: false)",
      )
      suppressDialogProp.addProperty("default", false)
      schema.add("suppress_dialog", suppressDialogProp)

      return addAccessTokenToSchema(schema)
    }

  @Throws(Exception::class)
  override fun executeAuthenticated(arguments: JsonObject): JsonObject {
    log("UpdateConfigTool called with arguments: " + getSafeArgumentsString(arguments))

    if (!arguments.has("config_json")) {
      throw Exception("config_json parameter is required")
    }

    val configJson = arguments.getAsJsonObject("config_json")
    val backup = if (arguments.has("backup")) arguments.get("backup").asBoolean else true
    val suppressDialog =
      if (arguments.has("suppress_dialog")) arguments.get("suppress_dialog").asBoolean else false

    try {
      log("UpdateConfigTool step 1: Starting configuration update")

      // 更新前の設定を一時ファイルに書いておき、更新が受け付けられてから確定する。
      // 断られた更新でバックアップを残すと、正しい更新のバックアップと紛れるため
      val pendingBackup = if (backup) prepareConfigBackup() else null
      log("UpdateConfigTool step 2: Current configuration saved to a pending backup")

      var backupInfo: JsonObject? = null
      try {
        log("UpdateConfigTool step 3: Updating configuration")
        updateConfiguration(configJson, suppressDialog)
        log("UpdateConfigTool step 4: Configuration updated successfully")
      } catch (e: Exception) {
        pendingBackup?.discard()
        throw e
      }

      if (pendingBackup != null) {
        log("UpdateConfigTool step 5: Committing backup")
        backupInfo = pendingBackup.commit()
      }

      log("UpdateConfigTool step 6: Building response data")
      val data = JsonObject()
      data.addProperty("success", true)
      data.addProperty("backup_created", backup)
      if (backupInfo != null) {
        data.add("backup_info", backupInfo)
      }
      data.addProperty("config_updated", true)

      val jsonText = data.toString()
      log("UpdateConfigTool step 7: Response data JSON: $jsonText")

      val content = JsonObject()
      content.addProperty("type", "text")
      content.addProperty("text", jsonText)

      val contentArray = JsonArray()
      contentArray.add(content)

      val result = JsonObject()
      result.add("content", contentArray)

      val resultJson = result.toString()
      log("UpdateConfigTool step 8: Final result JSON length: " + resultJson.length)
      log("UpdateConfigTool step 9: Configuration update completed successfully")
      return result
    } catch (e: Exception) {
      log("UpdateConfigTool error: " + e.message)
      e.printStackTrace()
      throw Exception("Failed to update configuration: " + e.message)
    }
  }

  /** 確定前のバックアップ。commit で ID の名前に移し、discard で消す */
  private class PendingBackup(
    private val tempFile: File,
    private val backupFile: File,
    private val backupId: String,
    private val timestamp: String,
  ) {
    fun commit(): JsonObject {
      Files.move(tempFile.toPath(), backupFile.toPath(), StandardCopyOption.ATOMIC_MOVE)
      log("Created configuration backup: $backupId (${backupFile.path})")

      val backupInfo = JsonObject()
      backupInfo.addProperty("backup_id", backupId)
      backupInfo.addProperty("backup_path", backupFile.path)
      backupInfo.addProperty("timestamp", timestamp)
      return backupInfo
    }

    fun discard() {
      if (tempFile.delete()) {
        log("Discarded pending backup: $backupId")
      }
    }
  }

  @Throws(Exception::class)
  private fun prepareConfigBackup(): PendingBackup {
    val backupDir = File("backup")
    if (!backupDir.exists()) {
      backupDir.mkdirs()
    }

    val configText = getConfigFromHttpApiForBackup()
    val backupConfig: JsonObject? = gson.fromJson(configText, JsonObject::class.java)

    val now = Instant.now()
    val timestamp = timestampFormat.format(now)
    val baseId = "backup_" + backupIdFormat.format(now)

    // 同じミリ秒の呼び出しでも、既にある（確定前を含む）バックアップを上書きしない
    var backupId = baseId
    var suffix = 1
    while (true) {
      val tempFile = File(backupDir, "$backupId.json.tmp")
      val backupFile = File(backupDir, "$backupId.json")
      if (!backupFile.exists() && tempFile.createNewFile()) {
        try {
          Files.newBufferedWriter(tempFile.toPath(), Charsets.UTF_8).use { writer ->
            gson.toJson(backupConfig, writer)
          }
        } catch (e: IOException) {
          tempFile.delete()
          throw Exception("Failed to create backup file: " + e.message)
        }
        log("Backup content size: " + configText.length + " characters")
        return PendingBackup(tempFile, backupFile, backupId, timestamp)
      }
      suffix++
      backupId = baseId + "_" + suffix
    }
  }

  @Throws(Exception::class)
  private fun updateConfiguration(configJson: JsonObject, suppressDialog: Boolean) {
    log("UpdateConfigTool starting configuration update using HTTP API")

    // HTTP POST APIで設定を更新（削除処理も自動実行）
    updateConfigViaHttpApi(configJson.toString(), suppressDialog)

    log("UpdateConfigTool configuration update completed using HTTP API")
  }

  @Throws(Exception::class)
  private fun updateConfigViaHttpApi(configJsonString: String, suppressDialog: Boolean) {
    // 設定済みAccessTokenを取得（HTTPリクエスト用）
    val accessToken = getConfiguredAccessToken()

    // HTTP POSTリクエスト
    val url = URI("http://localhost:32349/config").toURL()
    val conn = url.openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.setRequestProperty("Authorization", accessToken)
    // charset を付けないと NanoHTTPD が US-ASCII として読み、日本語などが壊れる
    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
    if (suppressDialog) {
      conn.setRequestProperty("X-Suppress-Dialog", "true")
    }
    conn.doOutput = true
    conn.connectTimeout = 5000
    conn.readTimeout = 60000

    // リクエストボディを送信
    conn.outputStream.use { os ->
      val input = configJsonString.toByteArray(Charsets.UTF_8)
      os.write(input, 0, input.size)
    }

    val responseCode = conn.responseCode
    if (responseCode != 200) {
      // エラーレスポンスがある場合は読み取り
      var errorMessage = "HTTP API returned status: $responseCode"
      if (conn.errorStream != null) {
        BufferedReader(InputStreamReader(conn.errorStream)).use { reader ->
          val error = StringBuilder()
          var line: String?
          while (reader.readLine().also { line = it } != null) {
            error.append(line)
          }
          if (error.length > 0) {
            errorMessage += ". Error: $error"
          }
        }
      }
      throw Exception(
        "$errorMessage. Check if config sharing is enabled and user confirmed the operation."
      )
    }

    // 成功レスポンスを読み取り（必要に応じて）
    BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
      val response = StringBuilder()
      var line: String?
      while (reader.readLine().also { line = it } != null) {
        response.append(line)
      }
      log("HTTP API response: $response")
    }

    conn.disconnect()
  }

  @Throws(Exception::class)
  private fun getConfigFromHttpApiForBackup(): String {
    // 設定済みAccessTokenを取得（HTTPリクエスト用）
    val accessToken = getConfiguredAccessToken()

    // HTTP GETリクエスト
    val url = URI("http://localhost:32349/config").toURL()
    val conn = url.openConnection() as HttpURLConnection
    conn.requestMethod = "GET"
    conn.setRequestProperty("Authorization", accessToken)
    conn.connectTimeout = 5000
    conn.readTimeout = 60000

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
}
