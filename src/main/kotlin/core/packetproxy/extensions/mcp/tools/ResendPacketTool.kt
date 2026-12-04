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
import java.nio.charset.Charset
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Random
import java.util.UUID
import java.util.regex.Pattern
import packetproxy.controller.ResendController
import packetproxy.model.OneShotPacket
import packetproxy.model.Packets
import packetproxy.util.Logging.log

/** パケット再送ツール パケットを指定回数再送し、改変オプションもサポート */
class ResendPacketTool : AuthenticatedMCPTool() {

  override val name: String = "resend_packet"

  override val description: String =
    "Resend a packet with optional modifications and multiple count support"

  override val inputSchema: JsonObject
    get() {
      val schema = JsonObject()

      val packetIdProp = JsonObject()
      packetIdProp.addProperty("type", "integer")
      packetIdProp.addProperty("description", "ID of the packet to resend")
      schema.add("packet_id", packetIdProp)

      val countProp = JsonObject()
      countProp.addProperty("type", "integer")
      countProp.addProperty("description", "Number of times to send the packet (default: 1)")
      countProp.addProperty("default", 1)
      schema.add("count", countProp)

      val intervalProp = JsonObject()
      intervalProp.addProperty("type", "integer")
      intervalProp.addProperty("description", "Interval between sends in milliseconds (default: 0)")
      intervalProp.addProperty("default", 0)
      schema.add("interval_ms", intervalProp)

      val modificationsProp = JsonObject()
      modificationsProp.addProperty("type", "array")
      modificationsProp.addProperty(
        "description",
        "Array of modification rules to apply to the packet",
      )
      val modificationItem = JsonObject()
      modificationItem.addProperty("type", "object")
      val modificationProps = JsonObject()

      val targetProp = JsonObject()
      targetProp.addProperty("type", "string")
      val targetEnum = JsonArray()
      targetEnum.add("request")
      targetEnum.add("response")
      targetEnum.add("both")
      targetProp.add("enum", targetEnum)
      targetProp.addProperty("description", "Target to modify: request, response, or both")
      modificationProps.add("target", targetProp)

      val typeProp = JsonObject()
      typeProp.addProperty("type", "string")
      val typeEnum = JsonArray()
      typeEnum.add("regex_replace")
      typeEnum.add("header_add")
      typeEnum.add("header_modify")
      typeProp.add("enum", typeEnum)
      typeProp.addProperty("description", "Type of modification")
      modificationProps.add("type", typeProp)

      val patternProp = JsonObject()
      patternProp.addProperty("type", "string")
      patternProp.addProperty("description", "Regex pattern for regex_replace type")
      modificationProps.add("pattern", patternProp)

      val replacementProp = JsonObject()
      replacementProp.addProperty("type", "string")
      replacementProp.addProperty(
        "description",
        "Replacement string for regex_replace or value for headers",
      )
      modificationProps.add("replacement", replacementProp)

      val nameProp = JsonObject()
      nameProp.addProperty("type", "string")
      nameProp.addProperty("description", "Header name for header_add/header_modify")
      modificationProps.add("name", nameProp)

      val valueProp = JsonObject()
      valueProp.addProperty("type", "string")
      valueProp.addProperty("description", "Header value for header_add/header_modify")
      modificationProps.add("value", valueProp)

      modificationItem.add("properties", modificationProps)
      modificationsProp.add("items", modificationItem)
      schema.add("modifications", modificationsProp)

      val asyncProp = JsonObject()
      asyncProp.addProperty("type", "boolean")
      asyncProp.addProperty("description", "Execute asynchronously (default: false)")
      asyncProp.addProperty("default", false)
      schema.add("async", asyncProp)

      val allowDuplicateHeadersProp = JsonObject()
      allowDuplicateHeadersProp.addProperty("type", "boolean")
      allowDuplicateHeadersProp.addProperty(
        "description",
        "Allow duplicate headers when adding/modifying headers (default: false - replace existing headers)",
      )
      allowDuplicateHeadersProp.addProperty("default", false)
      schema.add("allow_duplicate_headers", allowDuplicateHeadersProp)

      // access_tokenを追加
      return addAccessTokenToSchema(schema)
    }

  @Throws(Exception::class)
  override fun executeAuthenticated(arguments: JsonObject): JsonObject {
    log("ResendPacketTool called with arguments: " + getSafeArgumentsString(arguments))
    log("ResendPacketTool: Starting packet resend operation")

    // パラメータ取得
    if (!arguments.has("packet_id")) {
      throw IllegalArgumentException("packet_id parameter is required")
    }

    val packetId = arguments.get("packet_id").asInt
    val count = if (arguments.has("count")) arguments.get("count").asInt else 1
    val intervalMs = if (arguments.has("interval_ms")) arguments.get("interval_ms").asInt else 0
    val async = if (arguments.has("async")) arguments.get("async").asBoolean else false
    val allowDuplicateHeaders =
      if (arguments.has("allow_duplicate_headers")) {
        arguments.get("allow_duplicate_headers").asBoolean
      } else {
        false
      }

    val modifications =
      if (arguments.has("modifications")) {
        arguments.getAsJsonArray("modifications")
      } else {
        JsonArray()
      }

    log(
      "ResendPacketTool: packet_id=" +
        packetId +
        ", count=" +
        count +
        ", interval=" +
        intervalMs +
        "ms, async=" +
        async +
        ", allowDuplicateHeaders=" +
        allowDuplicateHeaders
    )

    // パケットを取得
    val originalPacket =
      Packets.getInstance().query(packetId)
        ?: throw IllegalArgumentException("Packet with ID $packetId not found")

    // 適切なデータを使ってOneShotPacketを作成
    // 改変データがあれば改変データを、なければ送信データを使用
    val originalOneShot: OneShotPacket? =
      if (originalPacket.modifiedData.size > 0) {
        originalPacket.oneShotFromModifiedData
      } else if (originalPacket.sentData.size > 0) {
        originalPacket.getOneShotPacket(originalPacket.sentData)
      } else {
        // デコードされたデータをフォールバックとして使用
        originalPacket.oneShotFromDecodedData
      }

    if (originalOneShot == null) {
      throw IllegalArgumentException("Cannot create OneShotPacket from packet ID $packetId")
    }

    log("ResendPacketTool: Original packet found, preparing for resend")

    // ジョブIDを生成
    val jobId = UUID.randomUUID().toString()

    val startTime = System.currentTimeMillis()
    var sentCount = 0
    var failedCount = 0

    try {
      val resendController = ResendController.getInstance()

      if (modifications.size() == 0) {
        // 改変なしの場合は単純再送
        log("ResendPacketTool: Simple resend without modifications, count=$count")
        for (i in 0 until count) {
          val temporaryId = UUID.randomUUID().toString()
          val jobPacket =
            OneShotPacket(
              originalOneShot.id,
              originalOneShot.listenPort,
              originalOneShot.client,
              originalOneShot.server,
              originalOneShot.serverName,
              originalOneShot.useSSL,
              originalOneShot.data,
              originalOneShot.encoder,
              originalOneShot.alpn,
              originalOneShot.direction,
              originalOneShot.conn,
              originalOneShot.group,
              jobId,
              temporaryId,
            )
          resendController.resend(jobPacket)
          sentCount++

          // インターバル待機（最後の送信後は待機しない）
          if (intervalMs > 0 && i < count - 1) {
            Thread.sleep(intervalMs.toLong())
          }
        }
      } else {
        // 複数回送信または改変ありの場合
        log(
          "ResendPacketTool: Complex resend with count=" +
            count +
            " and modifications=" +
            modifications.size()
        )

        for (i in 0 until count) {
          try {
            val temporaryId = UUID.randomUUID().toString()
            val modifiedPacket =
              applyModifications(
                originalOneShot,
                modifications,
                i + 1,
                allowDuplicateHeaders,
                jobId,
                temporaryId,
              )
            resendController.resend(modifiedPacket)
            sentCount++

            // インターバル待機（最後の送信後は待機しない）
            if (intervalMs > 0 && i < count - 1) {
              Thread.sleep(intervalMs.toLong())
            }
          } catch (e: Exception) {
            log("ResendPacketTool: Failed to send packet " + (i + 1) + ": " + e.message)
            failedCount++
          }
        }
      }
    } catch (e: Exception) {
      log("ResendPacketTool: Resend operation failed: " + e.message)
      failedCount = count - sentCount
      throw e
    }

    val executionTime = System.currentTimeMillis() - startTime

    // 結果作成
    val result = JsonObject()
    result.addProperty("success", failedCount == 0)
    result.addProperty("sent_count", sentCount)
    result.addProperty("failed_count", failedCount)
    result.addProperty("execution_time_ms", executionTime)
    result.addProperty("job_id", jobId)

    log(
      "ResendPacketTool: Completed. Sent: " +
        sentCount +
        ", Failed: " +
        failedCount +
        ", Time: " +
        executionTime +
        "ms"
    )
    return result
  }

  /** パケットに改変を適用 */
  @Throws(Exception::class)
  private fun applyModifications(
    original: OneShotPacket,
    modifications: JsonArray,
    index: Int,
    allowDuplicateHeaders: Boolean,
    jobId: String,
    temporaryId: String,
  ): OneShotPacket {
    if (modifications.size() == 0) {
      return original
    }

    log(
      "ResendPacketTool: Applying " +
        modifications.size() +
        " modifications to packet (index=" +
        index +
        ")"
    )

    var data = original.data.clone()
    var dataStr = String(data, Charset.defaultCharset())

    for (modElement in modifications) {
      val modification = modElement.asJsonObject

      val target =
        if (modification.has("target")) modification.get("target").asString else "request"
      val type = modification.get("type").asString

      log("ResendPacketTool: Applying modification type=$type, target=$target")

      when (type) {
        "regex_replace" -> dataStr = applyRegexReplace(dataStr, modification, index)
        "header_add" ->
          dataStr = applyHeaderAdd(dataStr, modification, index, allowDuplicateHeaders)
        "header_modify" ->
          dataStr = applyHeaderModify(dataStr, modification, index, allowDuplicateHeaders)
        else -> log("ResendPacketTool: Unknown modification type: $type")
      }
    }

    data = dataStr.toByteArray(Charset.defaultCharset())

    // 新しいOneShotPacketを作成
    val modifiedPacket =
      OneShotPacket(
        original.id,
        original.listenPort,
        original.client,
        original.server,
        original.serverName,
        original.useSSL,
        data,
        original.encoder,
        original.alpn,
        original.direction,
        original.conn,
        original.group,
        jobId,
        temporaryId,
      )

    return modifiedPacket
  }

  /** 正規表現置換を適用 */
  private fun applyRegexReplace(data: String, modification: JsonObject, index: Int): String {
    val pattern = modification.get("pattern").asString
    var replacement = modification.get("replacement").asString

    // 置換変数を処理
    replacement = processReplacementVariables(replacement, index)

    try {
      val regex = Pattern.compile(pattern)
      val matcher = regex.matcher(data)
      val result = matcher.replaceAll(replacement)
      log(
        "ResendPacketTool: Regex replace applied - pattern: " +
          pattern +
          ", replacement: " +
          replacement
      )
      return result
    } catch (e: Exception) {
      log("ResendPacketTool: Regex replace failed: " + e.message)
      return data
    }
  }

  /** ヘッダー追加を適用 */
  private fun applyHeaderAdd(
    data: String,
    modification: JsonObject,
    index: Int,
    allowDuplicateHeaders: Boolean,
  ): String {
    val name = modification.get("name").asString
    var value = modification.get("value").asString

    // 置換変数を処理
    value = processReplacementVariables(value, index)

    // HTTP形式のデータの場合、ヘッダー部分に追加
    if (data.contains("\r\n\r\n")) {
      val headerEnd = data.indexOf("\r\n\r\n")
      val headers = data.substring(0, headerEnd)
      val body = data.substring(headerEnd)

      // 重複を許可しない場合、既存ヘッダーがあるかチェック
      if (!allowDuplicateHeaders) {
        val pattern = "(?i)" + Pattern.quote(name) + ":\\s*[^\r\n]*"
        val regex = Pattern.compile(pattern)
        val matcher = regex.matcher(headers)
        if (matcher.find()) {
          // 既存ヘッダーを置換
          val result = matcher.replaceFirst("$name: $value") + body
          log("ResendPacketTool: Header replaced (no duplicates allowed) - $name: $value")
          return result
        }
      }

      // 新しいヘッダーを追加
      val newHeader = "$name: $value\r\n"
      val result = headers + "\r\n" + newHeader + body
      log("ResendPacketTool: Header added - $name: $value")
      return result
    }

    return data
  }

  /** ヘッダー変更を適用 */
  private fun applyHeaderModify(
    data: String,
    modification: JsonObject,
    index: Int,
    allowDuplicateHeaders: Boolean,
  ): String {
    val name = modification.get("name").asString
    var value = modification.get("value").asString

    // 置換変数を処理
    value = processReplacementVariables(value, index)

    // 既存ヘッダーを置換
    val pattern = "(?i)" + Pattern.quote(name) + ":\\s*[^\r\n]*"

    try {
      val regex = Pattern.compile(pattern)
      val matcher = regex.matcher(data)
      if (matcher.find()) {
        val replacement = "$name: $value"
        val result: String
        if (allowDuplicateHeaders) {
          // 重複を許可する場合は最初のヘッダーのみ変更
          result = matcher.replaceFirst(replacement)
        } else {
          // 重複を許可しない場合は全ての同名ヘッダーを置換
          result = matcher.replaceAll(replacement)
        }
        log(
          "ResendPacketTool: Header modified - " +
            name +
            ": " +
            value +
            " (allowDuplicates=" +
            allowDuplicateHeaders +
            ")"
        )
        return result
      } else {
        // ヘッダーが見つからない場合は追加
        return applyHeaderAdd(data, modification, index, allowDuplicateHeaders)
      }
    } catch (e: Exception) {
      log("ResendPacketTool: Header modify failed: " + e.message)
      return data
    }
  }

  /** 置換変数を処理 */
  private fun processReplacementVariables(input: String, index: Int): String {
    var result = input

    // {{index}} - 送信順序
    result = result.replace("{{index}}", index.toString())

    // {{timestamp}} - Unix timestamp
    result = result.replace("{{timestamp}}", (System.currentTimeMillis() / 1000).toString())

    // {{random}} - ランダム文字列
    if (result.contains("{{random}}")) {
      val randomStr = generateRandomString(8)
      result = result.replace("{{random}}", randomStr)
    }

    // {{uuid}} - UUID v4
    if (result.contains("{{uuid}}")) {
      val uuid = UUID.randomUUID().toString()
      result = result.replace("{{uuid}}", uuid)
    }

    // {{datetime}} - ISO 8601形式日時
    if (result.contains("{{datetime}}")) {
      val datetime = Instant.now().atOffset(ZoneOffset.UTC).format(DateTimeFormatter.ISO_INSTANT)
      result = result.replace("{{datetime}}", datetime)
    }

    return result
  }

  /** ランダム文字列生成 */
  private fun generateRandomString(length: Int): String {
    val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    val random = Random()
    val sb = StringBuilder()

    for (i in 0 until length) {
      sb.append(chars[random.nextInt(chars.length)])
    }

    return sb.toString()
  }
}
