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
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.regex.Pattern
import packetproxy.util.Logging.getLogText
import packetproxy.util.Logging.log

class LogTool : AuthenticatedMCPTool() {

  private val dateFormat =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)
  private val dtf = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss")
  private val gson = Gson()

  override val name: String = "get_logs"

  override val description: String = "Get logs from PacketProxy"

  override val inputSchema: JsonObject
    get() {
      val schema = JsonObject()

      val levelProp = JsonObject()
      levelProp.addProperty("type", "string")
      levelProp.addProperty("description", "Log level filter: debug, info, warn, error")
      levelProp.addProperty("default", "info")
      schema.add("level", levelProp)

      val limitProp = JsonObject()
      limitProp.addProperty("type", "integer")
      limitProp.addProperty("description", "Maximum number of log entries to return")
      limitProp.addProperty("default", 100)
      schema.add("limit", limitProp)

      val sinceProp = JsonObject()
      sinceProp.addProperty("type", "string")
      sinceProp.addProperty(
        "description",
        "Start time in ISO 8601 format (e.g., 2025-01-15T00:00:00Z)",
      )
      schema.add("since", sinceProp)

      val filterProp = JsonObject()
      filterProp.addProperty("type", "string")
      filterProp.addProperty("description", "Regular expression filter for log messages")
      schema.add("filter", filterProp)

      return addAccessTokenToSchema(schema)
    }

  @Throws(Exception::class)
  override fun executeAuthenticated(arguments: JsonObject): JsonObject {
    log("LogTool called with arguments: " + getSafeArgumentsString(arguments))

    val level = if (arguments.has("level")) arguments.get("level").asString else "info"
    val limit = if (arguments.has("limit")) arguments.get("limit").asInt else 100
    val since: String? = if (arguments.has("since")) arguments.get("since").asString else null
    val filter: String? = if (arguments.has("filter")) arguments.get("filter").asString else null

    // Validate parameters
    if (limit < 1 || limit > 1000) {
      throw Exception("Limit must be between 1 and 1000")
    }

    if (!isValidLogLevel(level)) {
      throw Exception("Invalid log level. Use: debug, info, warn, error")
    }

    val sinceInstant: Instant? = since?.let { parseSince(it) }

    var filterPattern: Pattern? = null
    if (filter != null && !filter.trim { it <= ' ' }.isEmpty()) {
      try {
        filterPattern = Pattern.compile(filter, Pattern.CASE_INSENSITIVE)
      } catch (e: Exception) {
        throw Exception("Invalid regex pattern: " + e.message)
      }
    }

    try {
      // 実際のログ取得処理
      // PacketProxyのログはutil.Loggingを通してGUILogに保存されているため、
      // そこからログエントリを取得する
      val logEntries = getLogEntriesFromGUILog(level, sinceInstant, filterPattern, limit)

      val logsArray = JsonArray()
      for (entry in logEntries) {
        val logJson = JsonObject()
        logJson.addProperty("timestamp", formatTimestamp(entry.timestamp))
        logJson.addProperty("level", entry.level)
        logJson.addProperty("message", entry.message)
        logJson.addProperty("thread", entry.thread)
        logJson.addProperty("class", entry.className)
        logsArray.add(logJson)
      }

      val data = JsonObject()
      data.add("logs", logsArray)
      data.addProperty("total_count", logEntries.size)
      data.addProperty("has_more", logEntries.size >= limit)

      val content = JsonObject()
      content.addProperty("type", "text")
      content.addProperty("text", gson.toJson(data))

      val contentArray = JsonArray()
      contentArray.add(content)

      val result = JsonObject()
      result.add("content", contentArray)

      log("LogTool returning " + logsArray.size() + " log entries")
      return result
    } catch (e: Exception) {
      log("LogTool error: " + e.message)
      throw Exception("Failed to get logs: " + e.message)
    }
  }

  private fun isValidLogLevel(level: String): Boolean {
    return level == "debug" || level == "info" || level == "warn" || level == "error"
  }

  private fun getLogEntriesFromGUILog(
    level: String,
    since: Instant?,
    filter: Pattern?,
    limit: Int,
  ): List<LogEntry> {
    val entries: MutableList<LogEntry> = ArrayList()

    try {
      val logText: String? = getLogText()

      if (logText != null && !logText.trim { it <= ' ' }.isEmpty()) {
        // ログテキストを行ごとに分析
        val lines = logText.split("\n")

        for (line in lines) {
          if (line.trim { it <= ' ' }.isEmpty()) {
            continue
          }

          val entry = parseLogLine(line.trim { it <= ' ' })
          if (entry != null) {
            entries.add(entry)
          }
        }
      }

      // 最新のログが上に来るようにリバース
      java.util.Collections.reverse(entries)
    } catch (e: Exception) {
      log("Error getting log entries: " + e.message)
    }

    // フィルタリング適用
    val filteredEntries: MutableList<LogEntry> = ArrayList()
    for (entry in entries) {
      // レベルフィルタ
      if (!matchesLogLevel(entry.level, level)) {
        continue
      }

      // 時間フィルタ
      if (since != null && entry.timestamp.toInstant().isBefore(since)) {
        continue
      }

      // 正規表現フィルタ
      if (filter != null && !filter.matcher(entry.message).find()) {
        continue
      }

      filteredEntries.add(entry)

      // 制限チェック
      if (filteredEntries.size >= limit) {
        break
      }
    }

    return filteredEntries
  }

  private fun matchesLogLevel(entryLevel: String, filterLevel: String): Boolean {
    // レベルの優先度: debug < info < warn < error
    val entryPriority = getLogLevelPriority(entryLevel)
    val filterPriority = getLogLevelPriority(filterLevel)
    return entryPriority >= filterPriority
  }

  private fun getLogLevelPriority(level: String): Int {
    return when (level.lowercase(Locale.getDefault())) {
      "debug" -> 0
      "info" -> 1
      "warn" -> 2
      "error" -> 3
      else -> 1 // デフォルトはinfo
    }
  }

  internal fun formatTimestamp(timestamp: java.util.Date): String {
    return dateFormat.format(timestamp.toInstant())
  }

  // 末尾に Z かオフセットがあればその時刻、無ければこの端末の時刻として読む
  internal fun parseSince(since: String): Instant {
    try {
      return OffsetDateTime.parse(since).toInstant()
    } catch (e: DateTimeParseException) {
      // 時刻帯が無いので下で読む
    }
    try {
      return LocalDateTime.parse(since, DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
        .atZone(ZoneId.systemDefault())
        .toInstant()
    } catch (e: DateTimeParseException) {
      throw Exception("Invalid date format. Use ISO 8601 format (e.g., 2025-01-15T00:00:00Z)")
    }
  }

  internal fun parseLogLine(line: String): LogEntry? {
    try {
      // PacketProxyのログ形式: "yyyy/MM/dd HH:mm:ss message"
      // util.Loggingの形式に基づく
      if (line.length < 19) {
        return null // 最小の日時フォーマット長より短い
      }

      val dateTimePart = line.substring(0, 19)
      // Logging.formatString は日時（19字）の後に空白を5つ置いて本文を書く
      val messagePart = if (line.length > MESSAGE_OFFSET) line.substring(MESSAGE_OFFSET) else ""

      // 日時をパース
      var timestamp: java.util.Date
      try {
        val localDateTime = LocalDateTime.parse(dateTimePart, dtf)
        timestamp = java.util.Date.from(localDateTime.atZone(ZoneId.systemDefault()).toInstant())
      } catch (e: DateTimeParseException) {
        // 日時パースに失敗した場合は現在時刻を使用
        timestamp = java.util.Date()
      }

      // ログレベルを推定（メッセージ内容から）
      var level = "info" // デフォルト
      val lowerMessage = messagePart.lowercase(Locale.getDefault())
      if (
        lowerMessage.contains("error") ||
          lowerMessage.contains("exception") ||
          lowerMessage.contains("failed") ||
          lowerMessage.contains("fail")
      ) {
        level = "error"
      } else if (lowerMessage.contains("warn") || lowerMessage.contains("warning")) {
        level = "warn"
      } else if (lowerMessage.contains("debug")) {
        level = "debug"
      }

      // スレッド名とクラス名を推定
      val thread = "main" // デフォルト
      var className = "packetproxy" // デフォルト

      // メッセージからクラス名を抽出を試行
      if (messagePart.contains("MCP")) {
        className = "packetproxy.extensions.mcp"
      } else if (messagePart.contains("Server")) {
        className = "packetproxy.extensions.mcp.MCPServer"
      } else if (messagePart.contains("Tool")) {
        className = "packetproxy.extensions.mcp.tools"
      }

      return LogEntry(timestamp, level, messagePart, thread, className)
    } catch (e: Exception) {
      // パースに失敗した場合はnullを返す
      return null
    }
  }

  // ログエントリを表すクラス
  internal class LogEntry(
    val timestamp: java.util.Date,
    val level: String,
    val message: String,
    val thread: String,
    val className: String,
  )

  companion object {
    /** Logging.formatString の前置き（"yyyy/MM/dd HH:mm:ss" の19字と空白5字）の長さ */
    internal const val MESSAGE_OFFSET = 24
  }
}
