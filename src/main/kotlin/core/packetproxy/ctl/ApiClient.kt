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
package packetproxy.ctl

import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.time.Duration

/**
 * Calls the local API of PacketProxy in server mode. The token is read from the connection file.
 */
internal class ApiClient(private val home: Path, private val port: Int) {
  private val client: HttpClient =
    HttpClient.newBuilder()
      .version(HttpClient.Version.HTTP_1_1)
      // The token must not pass through a proxy that the user may have configured.
      .proxy(HttpClient.Builder.NO_PROXY)
      .followRedirects(HttpClient.Redirect.NEVER)
      .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
      .build()

  /** Returns the body of a 2xx response. Other responses and failures throw [CtlException]. */
  fun get(path: String): String {
    val token = readToken()
    val request =
      HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
        .header("Authorization", "Bearer $token")
        .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
        .GET()
        .build()
    val response = send(request)
    val status = response.statusCode()
    if (status in 200..299) {
      return response.body()
    }
    throw apiError(status, response.body())
  }

  private fun send(request: HttpRequest): HttpResponse<String> =
    try {
      client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
    } catch (e: ConnectException) {
      throw unreachable("connection refused")
    } catch (e: HttpTimeoutException) {
      throw unreachable("timed out")
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw CtlException(EXIT_FAILURE, "interrupted")
    } catch (e: IOException) {
      throw CtlException(EXIT_FAILURE, "the request to the API failed")
    }

  private fun readToken(): String {
    val file = home.resolve(".packetproxy").resolve("api").resolve("$port.json")
    val text =
      try {
        Files.readString(file, StandardCharsets.UTF_8)
      } catch (e: NoSuchFileException) {
        throw unreachable("no connection file")
      } catch (e: IOException) {
        throw unreachable("connection file cannot be read")
      }
    val root =
      try {
        JsonParser.parseString(text)
      } catch (e: JsonParseException) {
        throw unreachable("connection file is malformed")
      }
    if (!root.isJsonObject) {
      throw unreachable("connection file is malformed")
    }
    val json = root.asJsonObject
    if (!isNumber(json.get("port")) || !isNumber(json.get("pid"))) {
      throw unreachable("connection file is malformed")
    }
    val token = json.get("token")
    // Only characters that are valid in an HTTP header value can be sent.
    val value =
      if (token != null && token.isJsonPrimitive && token.asJsonPrimitive.isString) {
        token.asString
      } else {
        ""
      }
    if (value.isEmpty() || !value.all { it.code in 0x21..0x7E }) {
      throw unreachable("connection file is malformed")
    }
    return value
  }

  private fun isNumber(element: JsonElement?): Boolean =
    element != null && element.isJsonPrimitive && element.asJsonPrimitive.isNumber

  private fun unreachable(reason: String): CtlException =
    CtlException(
      EXIT_UNREACHABLE,
      "PacketProxy does not seem to be running in server mode on port $port ($reason).\n" +
        "Start PacketProxy with --server, or pass the port it uses with --api-port.",
    )

  private fun apiError(status: Int, body: String): CtlException {
    val error =
      runCatching { JsonParser.parseString(body) }
        .getOrNull()
        ?.takeIf { it.isJsonObject }
        ?.asJsonObject
        ?.get("error")
        ?.takeIf { it.isJsonObject }
        ?.asJsonObject
    val code = error?.get("code")?.takeIf { isString(it) }?.asString
    val message = error?.get("message")?.takeIf { isString(it) }?.asString
    val detail =
      if (code == null || message == null) {
        "the API returned HTTP $status"
      } else {
        "$code (HTTP $status): $message"
      }
    val hint =
      if (status == 401) {
        "\nhint: the connection file may be out of date; start PacketProxy in server mode again."
      } else {
        ""
      }
    return CtlException(EXIT_FAILURE, neutralizeControls(detail) + hint)
  }

  private fun isString(element: JsonElement): Boolean =
    element.isJsonPrimitive && element.asJsonPrimitive.isString

  private companion object {
    const val CONNECT_TIMEOUT_SECONDS = 5L
    const val REQUEST_TIMEOUT_SECONDS = 30L
  }
}
