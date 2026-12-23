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
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Comparator
import java.util.Date
import java.util.Locale
import java.util.regex.Pattern
import javax.swing.RowFilter
import packetproxy.common.FilterTextParser
import packetproxy.model.Packet
import packetproxy.model.Packets
import packetproxy.util.Logging.log

class HistoryTool : AuthenticatedMCPTool() {

  private val dateFormat =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)
  private val gson = Gson()

  override val name = "get_history"

  override val description =
    "Get packet history from PacketProxy with filtering and ordering capabilities"

  override val inputSchema: JsonObject
    get() {
      val schema = JsonObject()

      val limitProp = JsonObject()
      limitProp.addProperty("type", "integer")
      limitProp.addProperty("description", "Maximum number of packets to return")
      limitProp.addProperty("default", 100)
      schema.add("limit", limitProp)

      val offsetProp = JsonObject()
      offsetProp.addProperty("type", "integer")
      offsetProp.addProperty("description", "Number of packets to skip")
      offsetProp.addProperty("default", 0)
      schema.add("offset", offsetProp)

      val filterProp = JsonObject()
      filterProp.addProperty("type", "string")
      filterProp.addProperty(
        "description",
        "PacketProxy Filter syntax for filtering packets. " +
          "Available columns: id, request, response, length, client_ip, client_port, server_ip, server_port, time, resend, modified, type, encode, alpn, group, full_text, full_text_i. " +
          "Note: method, url, status are NOT available for filtering (only for ordering). " +
          "Operators: == (equals), != (not equals), >= (greater or equal), <= (less or equal), =~ (regex match), !~ (regex not match), && (AND), || (OR). " +
          "Examples: 'type == HTTP', 'length > 1000', 'full_text_i =~ authorization', 'client_port == 80 && server_port == 443'",
      )
      schema.add("filter", filterProp)

      val orderProp = JsonObject()
      orderProp.addProperty("type", "string")
      orderProp.addProperty(
        "description",
        "Order by column and direction. Format: 'column asc' or 'column desc'. " +
          "Available columns: id, length, client_ip, client_port, server_ip, server_port, time, resend, modified, type, encode, group, method, url, status. " +
          "Examples: 'time desc', 'id asc', 'length desc', 'status asc'",
      )
      orderProp.addProperty("default", "id desc")
      schema.add("order", orderProp)

      return addAccessTokenToSchema(schema)
    }

  @Throws(Exception::class)
  override fun executeAuthenticated(arguments: JsonObject): JsonObject {
    log("HistoryTool called with arguments: " + getSafeArgumentsString(arguments))

    val limit = if (arguments.has("limit")) arguments.get("limit").asInt else 100
    val offset = if (arguments.has("offset")) arguments.get("offset").asInt else 0
    val filter: String? = if (arguments.has("filter")) arguments.get("filter").asString else null
    val order: String = if (arguments.has("order")) arguments.get("order").asString else "id desc"

    // Validate parameters
    if (limit < 1 || limit > 1000) {
      throw Exception("Limit must be between 1 and 1000")
    }
    if (offset < 0) {
      throw Exception("Offset must be non-negative")
    }

    try {
      val packets = Packets.getInstance()
      val allPackets: List<Packet> = packets.queryAll()
      var filteredPackets: List<Packet> = allPackets

      // Apply filter if provided
      if (filter != null && filter.trim { it <= ' ' }.isNotEmpty()) {
        filteredPackets = applyFilter(allPackets, filter)
      }

      // Apply ordering
      filteredPackets = applyOrdering(filteredPackets, order)

      val packetsArray = JsonArray()

      val totalCount = filteredPackets.size
      val startIndex = Math.min(offset, totalCount)
      val endIndex = Math.min(startIndex + limit, totalCount)

      for (i in startIndex until endIndex) {
        val packet = filteredPackets[i]
        val packetJson = convertPacketToJson(packet)
        packetsArray.add(packetJson)
      }

      val data = JsonObject()
      data.add("packets", packetsArray)
      data.addProperty("total_count", totalCount)
      data.addProperty("has_more", endIndex < totalCount)
      if (filter != null && filter.trim { it <= ' ' }.isNotEmpty()) {
        data.addProperty("filter_applied", filter)
      }
      data.addProperty("order_applied", order)

      val content = JsonObject()
      content.addProperty("type", "text")
      content.addProperty("text", gson.toJson(data))

      val contentArray = JsonArray()
      contentArray.add(content)

      val result = JsonObject()
      result.add("content", contentArray)

      log(
        "HistoryTool returning " +
          packetsArray.size() +
          " packets (filtered from " +
          allPackets.size +
          " total)"
      )
      return result
    } catch (e: Exception) {
      log("HistoryTool error: " + e.message)
      throw Exception("Failed to get packet history: " + e.message)
    }
  }

  @Throws(Exception::class)
  private fun applyFilter(packets: List<Packet>, filterText: String): List<Packet> {
    val filtered = ArrayList<Packet>()

    try {
      // Parse the filter using FilterTextParser
      val rowFilter = FilterTextParser.parse(filterText)

      for (packet in packets) {
        // Create a mock table entry to test the filter
        val rowData = createRowDataFromPacket(packet)
        val entry = MockTableEntry(rowData)

        if (rowFilter.include(entry)) {
          filtered.add(packet)
        }
      }
    } catch (e: Exception) {
      log("Filter parsing error: " + e.message)
      throw Exception("Invalid filter syntax: " + e.message)
    }

    return filtered
  }

  @Throws(Exception::class)
  private fun applyOrdering(packets: List<Packet>, orderString: String?): List<Packet> {
    if (orderString == null || orderString.trim { it <= ' ' }.isEmpty()) {
      return packets
    }

    val parts = Pattern.compile("\\s+").split(orderString.trim { it <= ' ' })
    if (parts.size != 2) {
      throw Exception("Invalid order format. Expected 'column asc|desc', got: $orderString")
    }

    val column = parts[0].lowercase(Locale.getDefault())
    val direction = parts[1].lowercase(Locale.getDefault())

    if (direction != "asc" && direction != "desc") {
      throw Exception("Invalid order direction. Expected 'asc' or 'desc', got: $direction")
    }

    val ascending = direction == "asc"
    val sortedPackets = ArrayList(packets)

    var comparator: Comparator<Packet> =
      getComparatorForColumn(column) ?: throw Exception("Invalid order column: $column")

    if (!ascending) {
      comparator = comparator.reversed()
    }

    sortedPackets.sortWith(comparator)
    return sortedPackets
  }

  private fun getComparatorForColumn(column: String): Comparator<Packet>? {
    return when (column) {
      "id" -> Comparator.comparing<Packet, Int> { it.id }
      "length" -> Comparator.comparing<Packet, Int> { it.decodedData.size }
      "client_ip" -> Comparator.comparing<Packet, String?>({ it.clientIP }, nullsLast())
      "client_port" -> Comparator.comparing<Packet, Int> { it.clientPort }
      "server_ip" -> Comparator.comparing<Packet, String?>({ it.serverIP }, nullsLast())
      "server_port" -> Comparator.comparing<Packet, Int> { it.serverPort }
      "time" -> Comparator.comparing<Packet, Date?>({ it.date }, nullsLast())
      "resend" -> Comparator.comparing<Packet, Boolean> { it.resend }
      "modified" -> Comparator.comparing<Packet, Boolean> { it.modified }
      "type" -> Comparator.comparing<Packet, String?>({ it.contentType }, nullsLast())
      "encode" -> Comparator.comparing<Packet, String?>({ it.encoder }, nullsLast())
      "group" -> Comparator.comparing<Packet, Long> { it.group }
      "method" -> Comparator.comparing<Packet, String?>({ extractMethod(it) }, nullsLast())
      "url" -> Comparator.comparing<Packet, String?>({ extractUrl(it) }, nullsLast())
      "status" -> Comparator.comparing<Packet, Int?>({ extractStatus(it) }, nullsLast())
      else -> null
    }
  }

  private fun extractMethod(packet: Packet): String? {
    try {
      val request = String(packet.decodedData, Charsets.UTF_8)
      val lines = Pattern.compile("\n").split(request)
      if (lines.isNotEmpty()) {
        val requestLine = Pattern.compile(" ").split(lines[0])
        if (requestLine.size >= 1) {
          return requestLine[0]
        }
      }
    } catch (e: Exception) {
      // Ignore
    }
    return null
  }

  private fun extractUrl(packet: Packet): String? {
    try {
      val request = String(packet.decodedData, Charsets.UTF_8)
      val lines = Pattern.compile("\n").split(request)
      if (lines.isNotEmpty()) {
        val requestLine = Pattern.compile(" ").split(lines[0])
        if (requestLine.size >= 2) {
          return requestLine[1]
        }
      }
    } catch (e: Exception) {
      // Ignore
    }
    return null
  }

  private fun extractStatus(packet: Packet): Int? {
    try {
      val request = String(packet.decodedData, Charsets.UTF_8)
      val lines = Pattern.compile("\n").split(request)
      if (lines.isNotEmpty()) {
        val requestLine = Pattern.compile(" ").split(lines[0])
        if (requestLine.size >= 3 && requestLine[0].startsWith("HTTP/")) {
          return Integer.parseInt(requestLine[1])
        }
      }
    } catch (e: Exception) {
      // Ignore
    }
    return null
  }

  private fun createRowDataFromPacket(packet: Packet): Array<Any?> {
    val rowData = arrayOfNulls<Any>(17) // Based on columnMapper size

    rowData[0] = packet.id // id

    // Extract request and response data
    try {
      val request = String(packet.decodedData, Charsets.UTF_8)
      rowData[1] = request // request
      rowData[2] = "" // response (not available in current packet data)
    } catch (e: Exception) {
      rowData[1] = ""
      rowData[2] = ""
    }

    rowData[3] = packet.decodedData.size // length
    rowData[4] = packet.clientIP // client_ip
    rowData[5] = packet.clientPort // client_port
    rowData[6] = packet.serverIP // server_ip
    rowData[7] = packet.serverPort // server_port
    rowData[8] = packet.date // time
    rowData[9] = packet.resend // resend
    rowData[10] = packet.modified // modified
    rowData[11] = packet.contentType // type
    rowData[12] = packet.encoder // encode
    rowData[13] = "" // alpn (not available)
    rowData[14] = packet.group // group
    rowData[15] = rowData[1] as String // full_text (same as request)
    rowData[16] = (rowData[1] as String).lowercase(Locale.getDefault()) // full_text_i (lowercase)

    return rowData
  }

  // Mock table entry class for filter testing
  private class MockTableEntry(private val data: Array<Any?>) : RowFilter.Entry<Any?, Any?>() {

    override fun getModel(): Any? {
      return null
    }

    override fun getValueCount(): Int {
      return data.size
    }

    override fun getValue(index: Int): Any? {
      return if (index < data.size) data[index] else null
    }

    override fun getStringValue(index: Int): String {
      val value = getValue(index)
      return value?.toString() ?: ""
    }

    override fun getIdentifier(): Any? {
      return null
    }
  }

  private fun convertPacketToJson(packet: Packet): JsonObject {
    val packetJson = JsonObject()

    packetJson.addProperty("id", packet.id)
    packetJson.addProperty("length", packet.decodedData.size)
    packetJson.addProperty("client_ip", packet.clientIP)
    packetJson.addProperty("client_port", packet.clientPort)
    packetJson.addProperty("server_ip", packet.serverIP)
    packetJson.addProperty("server_port", packet.serverPort)
    packetJson.addProperty("time", dateFormat.format(packet.date.toInstant()))
    packetJson.addProperty("resend", packet.resend)
    packetJson.addProperty("modified", packet.modified)
    packetJson.addProperty("type", packet.contentType)
    packetJson.addProperty("encode", packet.encoder)
    packetJson.addProperty("group", packet.group)

    // HTTPの場合、methodとurlとstatusを抽出
    try {
      val request = String(packet.decodedData, Charsets.UTF_8)
      val lines = Pattern.compile("\n").split(request)
      if (lines.isNotEmpty()) {
        val requestLine = Pattern.compile(" ").split(lines[0])
        if (requestLine.size >= 2) {
          packetJson.addProperty("method", requestLine[0])
          packetJson.addProperty("url", requestLine[1])
        }

        // レスポンスの場合、ステータスコードを抽出
        if (requestLine.size >= 3 && requestLine[0].startsWith("HTTP/")) {
          try {
            val status = Integer.parseInt(requestLine[1])
            packetJson.addProperty("status", status)
          } catch (e: NumberFormatException) {
            // ステータスコードが数値でない場合は無視
          }
        }
      }
    } catch (e: Exception) {
      // HTTP以外のパケットの場合は無視
    }

    return packetJson
  }
}
