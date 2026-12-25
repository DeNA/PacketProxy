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
import java.nio.charset.StandardCharsets
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.regex.Pattern
import packetproxy.model.Packet
import packetproxy.model.Packets
import packetproxy.util.Logging.log

class PacketDetailTool : AuthenticatedMCPTool() {

  private val dateFormat =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)
  private val gson = Gson()

  override val name = "get_packet_detail"

  override val description = "Get detailed information about a specific packet"

  override val inputSchema: JsonObject
    get() {
      val schema = JsonObject()

      val packetIdProp = JsonObject()
      packetIdProp.addProperty("type", "integer")
      packetIdProp.addProperty("description", "ID of the packet to retrieve")
      schema.add("packet_id", packetIdProp)

      val includeBodyProp = JsonObject()
      includeBodyProp.addProperty("type", "boolean")
      includeBodyProp.addProperty("description", "Whether to include request/response body")
      includeBodyProp.addProperty("default", true)
      schema.add("include_body", includeBodyProp)

      val includePairProp = JsonObject()
      includePairProp.addProperty("type", "boolean")
      includePairProp.addProperty(
        "description",
        "Whether to include paired packet (request when response specified, response when request specified)",
      )
      includePairProp.addProperty("default", false)
      schema.add("include_pair", includePairProp)

      return addAccessTokenToSchema(schema)
    }

  @Throws(Exception::class)
  override fun executeAuthenticated(arguments: JsonObject): JsonObject {
    log("PacketDetailTool called with arguments: " + getSafeArgumentsString(arguments))

    if (!arguments.has("packet_id")) {
      throw Exception("packet_id is required")
    }

    val packetId = arguments.get("packet_id").asInt
    val includeBody = !arguments.has("include_body") || arguments.get("include_body").asBoolean
    val includePair = arguments.has("include_pair") && arguments.get("include_pair").asBoolean

    try {
      val packets = Packets.getInstance()
      val packet: Packet? = packets.query(packetId)

      if (packet == null) {
        throw Exception("Packet not found: $packetId")
      }

      val data = buildPacketDetail(packet, includeBody, includePair)

      val content = JsonObject()
      content.addProperty("type", "text")
      content.addProperty("text", gson.toJson(data))

      val contentArray = JsonArray()
      contentArray.add(content)

      val result = JsonObject()
      result.add("content", contentArray)

      log("PacketDetailTool returning packet $packetId")
      return result
    } catch (e: Exception) {
      log("PacketDetailTool error: " + e.message)
      throw Exception("Failed to get packet detail: " + e.message)
    }
  }

  @Throws(Exception::class)
  private fun buildPacketDetail(
    packet: Packet,
    includeBody: Boolean,
    includePair: Boolean,
  ): JsonObject {
    val result = JsonObject()

    if (includePair) {
      // Try to find the paired packet (request/response)
      val pairedPacket = findPairedPacket(packet)

      if (pairedPacket != null) {
        // Build paired request/response structure
        val requestPacket =
          if (packet.direction == Packet.Direction.CLIENT) packet else pairedPacket
        val responsePacket =
          if (packet.direction == Packet.Direction.SERVER) packet else pairedPacket

        // Request details
        val request = buildSinglePacketDetail(requestPacket, includeBody, "request")
        result.add("request", request)

        // Response details
        val response = buildSinglePacketDetail(responsePacket, includeBody, "response")
        result.add("response", response)

        // Add pairing information
        result.addProperty("paired", true)
        result.addProperty("requested_packet_id", packet.id)
        result.addProperty("group", packet.group)
        result.addProperty("conn", packet.conn)
      } else {
        // Single packet (no pair found)
        val singlePacket =
          buildSinglePacketDetail(
            packet,
            includeBody,
            if (packet.direction == Packet.Direction.CLIENT) "request" else "response",
          )
        if (packet.direction == Packet.Direction.CLIENT) {
          result.add("request", singlePacket)
          result.add("response", null)
        } else {
          result.add("request", null)
          result.add("response", singlePacket)
        }
        result.addProperty("paired", false)
        result.addProperty("requested_packet_id", packet.id)
        result.addProperty("group", packet.group)
        result.addProperty("conn", packet.conn)
      }
    } else {
      // Return only the requested packet
      val singlePacket =
        buildSinglePacketDetail(
          packet,
          includeBody,
          if (packet.direction == Packet.Direction.CLIENT) "request" else "response",
        )
      if (packet.direction == Packet.Direction.CLIENT) {
        result.add("request", singlePacket)
        result.add("response", null)
      } else {
        result.add("request", null)
        result.add("response", singlePacket)
      }
      result.addProperty("paired", false)
      result.addProperty("requested_packet_id", packet.id)
      result.addProperty("group", packet.group)
      result.addProperty("conn", packet.conn)
    }

    return result
  }

  @Throws(Exception::class)
  private fun findPairedPacket(packet: Packet): Packet? {
    val packets = Packets.getInstance()

    // Look for a packet with same group and conn but opposite direction
    val targetDirection =
      if (packet.direction == Packet.Direction.CLIENT) Packet.Direction.SERVER
      else Packet.Direction.CLIENT

    // Search through packets with same group
    // Note: This is a simple implementation. In a real system, you might want to
    // add specific query methods to Packets class for better performance
    val allPackets: List<Packet> = packets.queryAll()
    for (p in allPackets) {
      if (
        p.group == packet.group &&
          p.conn == packet.conn &&
          p.direction == targetDirection &&
          p.id != packet.id
      ) {
        return p
      }
    }
    return null
  }

  @Throws(Exception::class)
  private fun buildSinglePacketDetail(
    packet: Packet,
    includeBody: Boolean,
    type: String,
  ): JsonObject {
    val result = JsonObject()

    // Basic packet info
    result.addProperty("id", packet.id)
    result.addProperty("length", packet.decodedData.size)
    result.addProperty("time", dateFormat.format(packet.date.toInstant()))
    result.addProperty("resend", packet.resend)
    result.addProperty("modified", packet.modified)
    result.addProperty("type", packet.contentType)
    result.addProperty("encode", packet.encoder)
    result.addProperty("direction", packet.direction.toString().lowercase(Locale.getDefault()))

    // Client/Server info
    val client = JsonObject()
    client.addProperty("ip", packet.clientIP)
    client.addProperty("port", packet.clientPort)
    result.add("client", client)

    val server = JsonObject()
    server.addProperty("ip", packet.serverIP)
    server.addProperty("port", packet.serverPort)
    result.add("server", server)

    // Parse HTTP data if possible
    try {
      val data = String(packet.decodedData, StandardCharsets.UTF_8)
      parseHttpData(result, data, includeBody)
    } catch (e: Exception) {
      // Not HTTP or parsing failed, include raw data
      if (includeBody) {
        result.addProperty("raw_data", String(packet.decodedData, StandardCharsets.UTF_8))
      }
    }

    return result
  }

  private fun parseHttpData(result: JsonObject, data: String, includeBody: Boolean) {
    val parts = data.split("\r\n\r\n", limit = 2)
    if (parts.isEmpty()) return

    val headers = parts[0]
    val body = if (parts.size > 1) parts[1] else ""

    val lines = Pattern.compile("\r\n").split(headers)
    if (lines.isEmpty()) return

    // Parse request/response line
    val firstLine = lines[0]
    if (firstLine.startsWith("HTTP/")) {
      // Response
      val statusParts = firstLine.split(" ", limit = 3)
      if (statusParts.size >= 2) {
        try {
          val status = Integer.parseInt(statusParts[1])
          result.addProperty("status", status)
          if (statusParts.size >= 3) {
            result.addProperty("status_text", statusParts[2])
          }
        } catch (e: NumberFormatException) {
          // Invalid status code
        }
      }
    } else {
      // Request
      val requestParts = firstLine.split(" ", limit = 3)
      if (requestParts.size >= 2) {
        result.addProperty("method", requestParts[0])
        result.addProperty("url", requestParts[1])
        if (requestParts.size >= 3) {
          result.addProperty("version", requestParts[2])
        }
      }
    }

    // Parse headers
    val headersArray = JsonArray()
    for (i in 1 until lines.size) {
      val line = lines[i]
      val colonIndex = line.indexOf(':')
      if (colonIndex > 0) {
        val header = JsonObject()
        header.addProperty("name", line.substring(0, colonIndex).trim { it <= ' ' })
        header.addProperty("value", line.substring(colonIndex + 1).trim { it <= ' ' })
        headersArray.add(header)
      }
    }
    result.add("headers", headersArray)

    // Include body if requested
    if (includeBody && body.isNotEmpty()) {
      result.addProperty("body", body)
    }
  }
}
