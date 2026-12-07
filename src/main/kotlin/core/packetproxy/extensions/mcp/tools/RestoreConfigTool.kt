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
import java.io.File
import java.io.FileReader
import java.io.IOException
import packetproxy.util.Logging.log

class RestoreConfigTool : AuthenticatedMCPTool() {

  private val gson = Gson()

  override val name: String = "restore_config"

  override val description: String =
    "Restore PacketProxy configuration from backup file with optional dialog suppression"

  override val inputSchema: JsonObject
    get() {
      val schema = JsonObject()

      val backupIdProp = JsonObject()
      backupIdProp.addProperty("type", "string")
      backupIdProp.addProperty(
        "description",
        "Backup ID to restore from (e.g., backup_20250103_120000_123)",
      )
      schema.add("backup_id", backupIdProp)

      val suppressDialogProp = JsonObject()
      suppressDialogProp.addProperty("type", "boolean")
      suppressDialogProp.addProperty(
        "description",
        "Suppress confirmation dialog for configuration restore (default: false)",
      )
      suppressDialogProp.addProperty("default", false)
      schema.add("suppress_dialog", suppressDialogProp)

      return addAccessTokenToSchema(schema)
    }

  @Throws(Exception::class)
  override fun executeAuthenticated(arguments: JsonObject): JsonObject {
    log("RestoreConfigTool called with arguments: " + getSafeArgumentsString(arguments))

    if (!arguments.has("backup_id")) {
      throw Exception("backup_id parameter is required")
    }

    val backupId = arguments.get("backup_id").asString
    val suppressDialog =
      if (arguments.has("suppress_dialog")) arguments.get("suppress_dialog").asBoolean else false

    try {
      log("RestoreConfigTool step 1: Loading backup configuration")
      val backupConfig = loadBackupConfig(backupId)
      log("RestoreConfigTool step 2: Backup configuration loaded successfully")

      log("RestoreConfigTool step 3: Restoring configuration using UpdateConfigTool")
      val updateArgs = JsonObject()
      updateArgs.add("config_json", backupConfig)
      updateArgs.addProperty("backup", true)
      updateArgs.addProperty("suppress_dialog", suppressDialog)
      updateArgs.addProperty("access_token", arguments.get("access_token").asString)

      val updateTool = UpdateConfigTool()
      updateTool.call(updateArgs)
      log("RestoreConfigTool step 4: Configuration restored successfully")

      log("RestoreConfigTool step 5: Building response data")
      val data = JsonObject()
      data.addProperty("success", true)
      data.addProperty("backup_id_restored", backupId)
      data.addProperty("config_restored", true)

      val jsonText = data.toString()
      log("RestoreConfigTool step 6: Response data JSON: $jsonText")

      val content = JsonObject()
      content.addProperty("type", "text")
      content.addProperty("text", jsonText)

      val contentArray = JsonArray()
      contentArray.add(content)

      val result = JsonObject()
      result.add("content", contentArray)

      val resultJson = result.toString()
      log("RestoreConfigTool step 7: Final result JSON length: " + resultJson.length)
      log("RestoreConfigTool step 8: Configuration restore completed successfully")
      return result
    } catch (e: Exception) {
      log("RestoreConfigTool error: " + e.message)
      e.printStackTrace()
      throw Exception("Failed to restore configuration: " + e.message)
    }
  }

  @Throws(Exception::class)
  private fun loadBackupConfig(backupId: String): JsonObject {
    // Construct backup file path
    val backupDir = File("backup")
    if (!backupDir.exists()) {
      throw Exception("Backup directory does not exist")
    }

    val backupFileName = "$backupId.json"
    val backupFile = File(backupDir, backupFileName)

    if (!backupFile.exists()) {
      throw Exception("Backup file not found: $backupFileName")
    }

    log("Loading backup from: " + backupFile.absolutePath)

    try {
      FileReader(backupFile).use { reader ->
        val backupConfig: JsonObject? = gson.fromJson(reader, JsonObject::class.java)

        if (backupConfig == null) {
          throw Exception("Invalid backup file format")
        }

        log("Backup configuration loaded successfully from: $backupFileName")
        return backupConfig
      }
    } catch (e: IOException) {
      log("Failed to read backup file: " + e.message)
      throw Exception("Failed to read backup file: " + e.message)
    } catch (e: Exception) {
      log("Failed to parse backup file: " + e.message)
      throw Exception("Failed to parse backup file: " + e.message)
    }
  }
}
