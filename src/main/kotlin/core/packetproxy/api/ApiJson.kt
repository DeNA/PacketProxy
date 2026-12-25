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
package packetproxy.api

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.sun.net.httpserver.HttpExchange
import java.nio.charset.StandardCharsets

/** A request that is refused with [status] and the JSON error body. */
internal class ApiError(
  val status: Int,
  val code: String,
  message: String,
  val headers: Map<String, String> = emptyMap(),
) : Exception(message)

internal data class ErrorBody(val error: ErrorDetail)

internal data class ErrorDetail(val code: String, val message: String)

internal object ApiJson {
  val gson: Gson = GsonBuilder().serializeNulls().disableHtmlEscaping().create()

  fun respond(
    exchange: HttpExchange,
    status: Int,
    body: Any,
    headers: Map<String, String> = emptyMap(),
  ) {
    val bytes = gson.toJson(body).toByteArray(StandardCharsets.UTF_8)
    exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
    exchange.responseHeaders.set("Cache-Control", "no-store")
    for ((name, value) in headers) {

      exchange.responseHeaders.set(name, value)
    }

    exchange.sendResponseHeaders(status, bytes.size.toLong())
    exchange.responseBody.use { it.write(bytes) }
  }
}
