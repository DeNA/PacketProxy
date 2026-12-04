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

import com.google.common.collect.ImmutableList
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.nio.charset.Charset
import java.util.UUID
import java.util.regex.Matcher
import java.util.regex.Pattern
import packetproxy.VulCheckerManager
import packetproxy.common.Range
import packetproxy.controller.ResendController
import packetproxy.model.OneShotPacket
import packetproxy.model.Packets
import packetproxy.util.Logging.log
import packetproxy.vulchecker.VulChecker
import packetproxy.vulchecker.generator.Generator

/** VulCheck脆弱性テストヘルパーツール 指定されたパケットにVulCheckテストケースを適用して連続送信を実行 */
class VulCheckHelperTool : AuthenticatedMCPTool() {

  override val name: String = "call_vulcheck_helper"

  override val description: String =
    "Execute VulCheck vulnerability tests with automatic payload generation and batch sending. Applies VulCheck test cases to specified packet locations and sends modified packets with configurable intervals. IMPORTANT: Currently supports Number and JWT vulnerability types only. For other vulnerability types, use bulk_send or resend_packet tools instead. For precise targeting, use regex patterns with positive lookahead assertions. Examples: To target '17' in 'X-Version: 17.0.4', use pattern: '17(?=\\.0\\.4)'. To target '123' in 'userId=123&other=456', use pattern: '(?<=userId=)123(?=&)'. To target specific values while preserving structure, use patterns like: 'sessionId=\\\\w+' with replacement 'sessionId=\$1'. The pattern field supports full regex syntax including lookahead/lookbehind assertions for precise matching without affecting surrounding text. Use replacement field to control how the matched text is substituted with VulCheck payloads."

  override val inputSchema: JsonObject
    get() {
      val schema = JsonObject()

      val packetIdProp = JsonObject()
      packetIdProp.addProperty("type", "integer")
      packetIdProp.addProperty(
        "description",
        "ID of the packet to use as base for VulCheck testing",
      )
      schema.add("packet_id", packetIdProp)

      val vulCheckTypeProp = JsonObject()
      vulCheckTypeProp.addProperty("type", "string")
      vulCheckTypeProp.addProperty(
        "description",
        "Type of VulCheck to perform (Number, JWT, etc.). Use 'list' to get available types.",
      )
      schema.add("vulcheck_type", vulCheckTypeProp)

      val targetLocationsProp = JsonObject()
      targetLocationsProp.addProperty("type", "array")
      targetLocationsProp.addProperty(
        "description",
        "Array of target locations in the packet where VulCheck payloads should be injected. Can specify either regex patterns or position ranges.",
      )
      val locationItem = JsonObject()
      locationItem.addProperty("type", "object")
      val locationProps = JsonObject()

      // Regex pattern approach (new)
      val patternProp = JsonObject()
      patternProp.addProperty("type", "string")
      patternProp.addProperty(
        "description",
        "Regex pattern to match target locations in the packet data",
      )
      locationProps.add("pattern", patternProp)

      val replacementProp = JsonObject()
      replacementProp.addProperty("type", "string")
      replacementProp.addProperty(
        "description",
        "Optional replacement template for pattern matches. If not specified, the entire match will be replaced.",
      )
      locationProps.add("replacement", replacementProp)

      // Position range approach (existing - for backward compatibility)
      val startProp = JsonObject()
      startProp.addProperty("type", "integer")
      startProp.addProperty(
        "description",
        "Start position of the target location in the packet data (alternative to pattern)",
      )
      locationProps.add("start", startProp)

      val endProp = JsonObject()
      endProp.addProperty("type", "integer")
      endProp.addProperty(
        "description",
        "End position of the target location in the packet data (alternative to pattern)",
      )
      locationProps.add("end", endProp)

      val descriptionProp = JsonObject()
      descriptionProp.addProperty("type", "string")
      descriptionProp.addProperty("description", "Optional description of this target location")
      locationProps.add("description", descriptionProp)

      locationItem.add("properties", locationProps)
      targetLocationsProp.add("items", locationItem)
      schema.add("target_locations", targetLocationsProp)

      val intervalProp = JsonObject()
      intervalProp.addProperty("type", "integer")
      intervalProp.addProperty(
        "description",
        "Interval between packet sends in milliseconds (default: 100)",
      )
      intervalProp.addProperty("default", 100)
      schema.add("interval_ms", intervalProp)

      val modeProp = JsonObject()
      modeProp.addProperty("type", "string")
      val modeEnum = JsonArray()
      modeEnum.add("sequential")
      modeEnum.add("parallel")
      modeProp.add("enum", modeEnum)
      modeProp.addProperty(
        "description",
        "Execution mode: sequential (with intervals) or parallel (all at once)",
      )
      modeProp.addProperty("default", "sequential")
      schema.add("mode", modeProp)

      val maxPayloadsProp = JsonObject()
      maxPayloadsProp.addProperty("type", "integer")
      maxPayloadsProp.addProperty(
        "description",
        "Maximum number of payloads to generate per location (default: 50, max: 1000)",
      )
      maxPayloadsProp.addProperty("default", 50)
      maxPayloadsProp.addProperty("maximum", 1000)
      schema.add("max_payloads", maxPayloadsProp)

      val timeoutProp = JsonObject()
      timeoutProp.addProperty("type", "integer")
      timeoutProp.addProperty(
        "description",
        "Timeout for entire operation in milliseconds (default: 300000 - 5 minutes)",
      )
      timeoutProp.addProperty("default", 300000)
      schema.add("timeout_ms", timeoutProp)

      // access_tokenを追加
      return addAccessTokenToSchema(schema)
    }

  @Throws(Exception::class)
  override fun executeAuthenticated(arguments: JsonObject): JsonObject {
    log("VulCheckHelperTool called with arguments: " + getSafeArgumentsString(arguments))
    log("VulCheckHelperTool: Starting VulCheck operation")

    // パラメータ取得
    if (!arguments.has("packet_id")) {
      throw IllegalArgumentException("packet_id parameter is required")
    }

    if (!arguments.has("vulcheck_type")) {
      throw IllegalArgumentException("vulcheck_type parameter is required")
    }

    val packetId = arguments.get("packet_id").asInt
    val vulCheckType = arguments.get("vulcheck_type").asString

    // 特別なケース: 利用可能なVulCheckタイプを一覧表示
    if ("list" == vulCheckType) {
      return getAvailableVulCheckTypes()
    }

    if (!arguments.has("target_locations")) {
      throw IllegalArgumentException("target_locations parameter is required")
    }

    val targetLocationsJson = arguments.getAsJsonArray("target_locations")
    val intervalMs = if (arguments.has("interval_ms")) arguments.get("interval_ms").asInt else 100
    val mode = if (arguments.has("mode")) arguments.get("mode").asString else "sequential"
    val maxPayloads = if (arguments.has("max_payloads")) arguments.get("max_payloads").asInt else 50
    val timeoutMs = if (arguments.has("timeout_ms")) arguments.get("timeout_ms").asInt else 300000

    log(
      "VulCheckHelperTool: packet_id=" +
        packetId +
        ", vulcheck_type=" +
        vulCheckType +
        ", locations=" +
        targetLocationsJson.size() +
        ", mode=" +
        mode +
        ", max_payloads=" +
        maxPayloads
    )

    // パケットを取得
    val originalPacket =
      Packets.getInstance().query(packetId)
        ?: throw IllegalArgumentException("Packet with ID $packetId not found")

    // OneShotPacketを作成
    val originalOneShot: OneShotPacket? =
      if (originalPacket.modifiedData.size > 0) {
        originalPacket.oneShotFromModifiedData
      } else if (originalPacket.sentData.size > 0) {
        originalPacket.getOneShotPacket(originalPacket.sentData)
      } else {
        originalPacket.oneShotFromDecodedData
      }

    if (originalOneShot == null) {
      throw IllegalArgumentException("Cannot create OneShotPacket from packet ID $packetId")
    }

    // VulCheckerを取得
    val vulChecker =
      VulCheckerManager.getInstance().createInstance(vulCheckType)
        ?: throw IllegalArgumentException(
          "VulCheck type '$vulCheckType' not found. Use 'list' to see available types."
        )

    // ジョブIDを生成
    val jobId = UUID.randomUUID().toString()

    // ターゲット位置を解析
    val targetLocations = parseTargetLocations(targetLocationsJson, originalOneShot.data)

    val startTime = System.currentTimeMillis()

    // VulCheckテストを実行
    val result =
      executeVulCheckTests(
        originalOneShot,
        vulChecker,
        targetLocations,
        intervalMs,
        mode,
        maxPayloads,
        timeoutMs,
        jobId,
      )

    val executionTime = System.currentTimeMillis() - startTime

    // 結果を構築
    val response = JsonObject()
    response.addProperty("success", result.overallSuccess)
    response.addProperty("vulcheck_type", vulCheckType)
    response.addProperty("mode", mode)
    response.addProperty("total_locations", targetLocations.size)
    response.addProperty("total_payloads_generated", result.totalPayloadsGenerated)
    response.addProperty("total_packets_sent", result.totalPacketsSent)
    response.addProperty("total_failed", result.totalFailed)
    response.addProperty("execution_time_ms", executionTime)
    response.addProperty("job_id", jobId)

    // 各ターゲット位置の結果
    val locationResults = JsonArray()
    for (locResult in result.locationResults) {
      val locJson = JsonObject()
      locJson.addProperty("start", locResult.range.positionStart)
      locJson.addProperty("end", locResult.range.positionEnd)
      locJson.addProperty("description", locResult.description)
      locJson.addProperty("payloads_generated", locResult.payloadsGenerated)
      locJson.addProperty("packets_sent", locResult.packetsSent)
      locJson.addProperty("packets_failed", locResult.packetsFailed)
      locJson.addProperty("execution_time_ms", locResult.executionTimeMs)

      // 生成されたペイロードの一覧
      val payloadsList = JsonArray()
      for (payload in locResult.generatedPayloads) {
        payloadsList.add(payload)
      }
      locJson.add("generated_payloads", payloadsList)

      locationResults.add(locJson)
    }
    response.add("location_results", locationResults)

    // パフォーマンス統計
    val performance = JsonObject()
    performance.addProperty("average_interval_ms", result.averageIntervalMs)
    performance.addProperty(
      "payloads_per_second",
      result.totalPacketsSent.toDouble() / (executionTime / 1000.0),
    )
    performance.addProperty(
      "success_rate_percent",
      if (result.totalPacketsSent > 0) {
        ((result.totalPacketsSent - result.totalFailed).toDouble() / result.totalPacketsSent) *
          100.0
      } else {
        0.0
      },
    )
    response.add("performance", performance)

    log(
      "VulCheckHelperTool: Completed. Generated " +
        result.totalPayloadsGenerated +
        " payloads, sent " +
        result.totalPacketsSent +
        " packets, " +
        result.totalFailed +
        " failed, time: " +
        executionTime +
        "ms"
    )

    return response
  }

  /** 利用可能なVulCheckタイプを取得 */
  @Throws(Exception::class)
  private fun getAvailableVulCheckTypes(): JsonObject {
    val manager = VulCheckerManager.getInstance()
    val vulCheckerNames: Array<String> = manager.vulCheckerNameList

    val result = JsonObject()
    result.addProperty("available_vulcheck_types", vulCheckerNames.joinToString(", "))

    val typesArray = JsonArray()
    val typeDetails: MutableMap<String, JsonObject> = HashMap()

    for (name in vulCheckerNames) {
      val checker = manager.createInstance(name)
      if (checker != null) {
        val typeInfo = JsonObject()
        typeInfo.addProperty("name", name)
        typeInfo.addProperty("description", "VulCheck tests for $name vulnerabilities")

        // ジェネレータの詳細を追加
        val generators: ImmutableList<Generator> = checker.generators
        val generatorsList = JsonArray()
        for (gen in generators) {
          val genInfo = JsonObject()
          genInfo.addProperty("name", gen.name)
          genInfo.addProperty("generate_on_start", gen.generateOnStart())
          generatorsList.add(genInfo)
        }
        typeInfo.add("generators", generatorsList)
        typeInfo.addProperty("generator_count", generators.size)

        typesArray.add(typeInfo)
        typeDetails[name] = typeInfo
      }
    }

    result.add("vulcheck_types", typesArray)
    result.addProperty("total_types", vulCheckerNames.size)

    return result
  }

  /** ターゲット位置を解析してTargetLocationリストに変換 */
  @Throws(Exception::class)
  private fun parseTargetLocations(
    targetLocations: JsonArray,
    packetData: ByteArray,
  ): List<TargetLocation> {
    val locations: MutableList<TargetLocation> = ArrayList()
    val packetStr = String(packetData, Charset.defaultCharset())

    for (element in targetLocations) {
      val location = element.asJsonObject

      // Check if regex pattern is specified
      if (location.has("pattern")) {
        // Regex-based approach
        val pattern = location.get("pattern").asString
        val replacement: String? =
          if (location.has("replacement")) location.get("replacement").asString else null
        val description =
          if (location.has("description")) {
            location.get("description").asString
          } else {
            "Pattern: $pattern"
          }

        // Find all matches for the pattern
        val regex = Pattern.compile(pattern)
        val matcher = regex.matcher(packetStr)

        var matchCount = 0
        while (matcher.find()) {
          matchCount++
          val start = matcher.start()
          val end = matcher.end()

          val targetLoc = TargetLocation()
          targetLoc.range = Range.of(start, end)
          targetLoc.description = "$description (match $matchCount)"
          targetLoc.pattern = pattern
          targetLoc.replacement = replacement
          targetLoc.originalMatch = matcher.group()

          locations.add(targetLoc)
        }

        if (matchCount == 0) {
          log("VulCheckHelperTool: No matches found for pattern: $pattern")
        }
      } else if (location.has("start") && location.has("end")) {
        // Position-based approach (backward compatibility)
        val start = location.get("start").asInt
        val end = location.get("end").asInt
        val description =
          if (location.has("description")) {
            location.get("description").asString
          } else {
            "Range $start-$end"
          }

        if (start < 0 || end < start || end > packetData.size) {
          throw IllegalArgumentException(
            "Invalid range: start=" + start + ", end=" + end + ", packet length=" + packetData.size
          )
        }

        val targetLoc = TargetLocation()
        targetLoc.range = Range.of(start, end)
        targetLoc.description = description
        targetLoc.originalMatch = packetStr.substring(start, end)

        locations.add(targetLoc)
      } else {
        throw IllegalArgumentException(
          "Each target location must have either 'pattern' or both 'start' and 'end' properties"
        )
      }
    }

    if (locations.isEmpty()) {
      throw IllegalArgumentException("No valid target locations found")
    }

    return locations
  }

  /** VulCheckテストを実行 */
  @Throws(Exception::class)
  private fun executeVulCheckTests(
    originalPacket: OneShotPacket,
    vulChecker: VulChecker,
    targetLocations: List<TargetLocation>,
    intervalMs: Int,
    mode: String,
    maxPayloads: Int,
    timeoutMs: Int,
    jobId: String,
  ): VulCheckResult {

    val result = VulCheckResult()
    result.overallSuccess = true

    // 各ターゲット位置に対してテストを実行
    for (locationIndex in 0 until targetLocations.size) {
      val targetLocation = targetLocations[locationIndex]

      log(
        "VulCheckHelperTool: Processing target location " +
          (locationIndex + 1) +
          "/" +
          targetLocations.size +
          " at range " +
          targetLocation.range.positionStart +
          "-" +
          targetLocation.range.positionEnd +
          " (" +
          targetLocation.description +
          ")"
      )

      val locResult =
        processTargetLocation(
          originalPacket,
          vulChecker,
          targetLocation,
          intervalMs,
          mode,
          maxPayloads,
          jobId,
        )

      result.locationResults.add(locResult)
      result.totalPayloadsGenerated += locResult.payloadsGenerated
      result.totalPacketsSent += locResult.packetsSent
      result.totalFailed += locResult.packetsFailed

      if (locResult.packetsFailed > 0) {
        result.overallSuccess = false
      }
    }

    // 平均間隔を計算
    if (result.totalPacketsSent > 1) {
      result.averageIntervalMs = intervalMs.toDouble() // sequentialモードの場合
    }

    return result
  }

  /** 特定のターゲット位置でVulCheckテストを実行 */
  @Throws(Exception::class)
  private fun processTargetLocation(
    originalPacket: OneShotPacket,
    vulChecker: VulChecker,
    targetLocation: TargetLocation,
    intervalMs: Int,
    mode: String,
    maxPayloads: Int,
    jobId: String,
  ): LocationResult {

    val result = LocationResult()
    result.range = targetLocation.range
    result.description = targetLocation.description

    val startTime = System.currentTimeMillis()

    // 元のパケットデータを取得
    val originalData = originalPacket.data
    val originalText = String(originalData, Charset.defaultCharset())

    // ターゲット範囲のデータを取得
    if (targetLocation.range.positionEnd > originalData.size) {
      throw IllegalArgumentException(
        "Target range exceeds packet data length: range end=" +
          targetLocation.range.positionEnd +
          ", data length=" +
          originalData.size
      )
    }

    val targetData =
      targetLocation.originalMatch
        ?: originalText.substring(
          targetLocation.range.positionStart,
          targetLocation.range.positionEnd,
        )

    // VulCheckのジェネレータを取得してペイロードを生成
    val generators: ImmutableList<Generator> = vulChecker.generators
    val resendController = ResendController.getInstance()

    var payloadCount = 0
    var sentCount = 0
    var failedCount = 0

    for (generator in generators) {
      if (payloadCount >= maxPayloads) {
        log("VulCheckHelperTool: Reached max payload limit ($maxPayloads)")
        break
      }

      try {
        val payload: String? = generator.generate(targetData)
        if (payload != null && payload != targetData) {
          result.generatedPayloads.add(payload)
          payloadCount++

          // パケットを改変して送信
          val modifiedText: String
          val targetPattern = targetLocation.pattern
          val targetReplacement = targetLocation.replacement
          if (targetPattern != null && targetReplacement != null) {
            // Regex pattern replacement approach
            val replacementTemplate = targetReplacement.replace("\$1", payload)
            val pattern = Pattern.compile(targetPattern)
            val matcher = pattern.matcher(originalText)

            // Find the specific match we're targeting
            val sb = StringBuffer()
            while (matcher.find()) {
              if (matcher.start() == targetLocation.range.positionStart) {
                // This is our target match
                matcher.appendReplacement(sb, Matcher.quoteReplacement(replacementTemplate))
                break
              } else {
                // Keep other matches unchanged
                matcher.appendReplacement(sb, Matcher.quoteReplacement(matcher.group()))
              }
            }
            matcher.appendTail(sb)
            modifiedText = sb.toString()
          } else {
            // Position-based replacement approach
            modifiedText =
              originalText.substring(0, targetLocation.range.positionStart) +
                payload +
                originalText.substring(targetLocation.range.positionEnd)
          }

          val modifiedData = modifiedText.toByteArray(Charset.defaultCharset())

          // ジョブ情報を付与してパケット作成
          val temporaryId = UUID.randomUUID().toString()
          val modifiedPacket =
            OneShotPacket(
              originalPacket.id,
              originalPacket.listenPort,
              originalPacket.client,
              originalPacket.server,
              originalPacket.serverName,
              originalPacket.useSSL,
              modifiedData,
              originalPacket.encoder,
              originalPacket.alpn,
              originalPacket.direction,
              originalPacket.conn,
              originalPacket.group,
              jobId,
              temporaryId,
            )

          // 送信モードに応じて処理
          if ("parallel" == mode) {
            // 並列送信 - すぐに送信
            try {
              resendController.resend(modifiedPacket)
              sentCount++
            } catch (e: Exception) {
              log("VulCheckHelperTool: Failed to send packet with payload: " + e.message)
              failedCount++
            }
          } else {
            // 順次送信 - 間隔を設けて送信
            try {
              resendController.resend(modifiedPacket)
              sentCount++

              if (intervalMs > 0 && payloadCount < maxPayloads && payloadCount < generators.size) {
                Thread.sleep(intervalMs.toLong())
              }
            } catch (e: Exception) {
              log("VulCheckHelperTool: Failed to send packet with payload: " + e.message)
              failedCount++
            }
          }
        }
      } catch (e: Exception) {
        log(
          "VulCheckHelperTool: Failed to generate payload with generator " +
            generator.name +
            ": " +
            e.message
        )
        failedCount++
      }
    }

    result.payloadsGenerated = payloadCount
    result.packetsSent = sentCount
    result.packetsFailed = failedCount
    result.executionTimeMs = System.currentTimeMillis() - startTime

    log(
      "VulCheckHelperTool: Location complete - generated " +
        payloadCount +
        " payloads, sent " +
        sentCount +
        " packets, " +
        failedCount +
        " failed"
    )

    return result
  }

  /** VulCheckテストの全体結果 */
  private class VulCheckResult {
    var overallSuccess = true
    var totalPayloadsGenerated = 0
    var totalPacketsSent = 0
    var totalFailed = 0
    var averageIntervalMs = 0.0
    val locationResults: MutableList<LocationResult> = ArrayList()
  }

  /** ターゲット位置の情報 */
  private class TargetLocation {
    lateinit var range: Range
    var description: String? = null
    var pattern: String? = null // regex pattern (if used)
    var replacement: String? = null // replacement template (if used)
    var originalMatch: String? = null // original matched text
  }

  /** 特定位置でのテスト結果 */
  private class LocationResult {
    lateinit var range: Range
    var description: String? = null
    var payloadsGenerated = 0
    var packetsSent = 0
    var packetsFailed = 0
    var executionTimeMs: Long = 0
    val generatedPayloads: MutableList<String> = ArrayList()
  }
}
