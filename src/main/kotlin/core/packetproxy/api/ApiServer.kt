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

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import packetproxy.util.Logging

/**
 * A read-only HTTP API on 127.0.0.1.
 *
 * Call [bind] first: it throws [java.net.BindException] when the port is in use and never falls
 * back to another port. Then [start] writes the token file and begins serving. [close] stops
 * serving and removes the token file; it waits for a [start] in progress, so the file is not left
 * behind.
 */
class ApiServer private constructor(private val http: HttpServer, private val home: Path) :
  Closeable {
  val address: InetSocketAddress = http.address
  val port: Int = address.port

  private val executor: ExecutorService =
    Executors.newFixedThreadPool(POOL_SIZE) { runnable ->
      Thread(runnable, "packetproxy-api").apply { isDaemon = true }
    }
  private val closed = AtomicBoolean(false)
  private var started = false
  private var tokenFile: ApiTokenFile? = null
  private var expectedToken = ByteArray(0)

  init {

    http.executor = executor
    http.createContext("/") { exchange -> handle(exchange) }
  }

  @Synchronized
  fun start() {
    check(!closed.get()) { "the API server is closed" }
    check(!started) { "the API server is already started" }

    val token = ApiTokenFile.newToken()
    val file = ApiTokenFile(port, token, home)
    try {

      tokenFile = file
      file.write()
      expectedToken = token.toByteArray(StandardCharsets.UTF_8)
      http.start()
      started = true
    } catch (e: Exception) {

      close()
      throw e
    }
  }

  /** The connection file that [start] writes; null before [start]. */
  fun tokenFilePath(): Path? = tokenFile?.path

  @Synchronized
  override fun close() {
    if (!closed.compareAndSet(false, true)) {
      return
    }

    http.stop(0)
    executor.shutdown()
    tokenFile?.delete()
  }

  private fun handle(exchange: HttpExchange) {
    try {

      authorize(exchange)
      route(exchange)
    } catch (e: ApiError) {

      ApiJson.respond(
        exchange,
        e.status,
        ErrorBody(ErrorDetail(e.code, e.message.orEmpty())),
        e.headers,
      )
    } catch (e: Exception) {

      Logging.errWithStackTrace(e)
      ApiJson.respond(exchange, 500, ErrorBody(ErrorDetail("internal_error", "internal error")))
    } finally {

      exchange.close()
    }
  }

  private fun authorize(exchange: HttpExchange) {
    val headers = exchange.requestHeaders
    if (headers.containsKey("Origin")) {

      throw ApiError(403, "forbidden_origin", "requests with an Origin header are not allowed")
    }

    val host = headers.getFirst("Host")
    if (host == null || hostName(host).lowercase() !in ALLOWED_HOSTS) {

      throw ApiError(403, "forbidden_host", "the Host header is not allowed")
    }

    val presented =
      headers
        .getFirst("Authorization")
        ?.takeIf { it.startsWith(BEARER_PREFIX) }
        ?.substring(BEARER_PREFIX.length)
    val matches =
      presented != null &&
        MessageDigest.isEqual(presented.toByteArray(StandardCharsets.UTF_8), expectedToken)
    if (!matches) {

      throw ApiError(401, "unauthorized", "a valid bearer token is required")
    }
  }

  private fun route(exchange: HttpExchange) {
    when (exchange.requestURI.rawPath) {
      "/v1/status" -> {

        requireGet(exchange)
        ApiJson.respond(exchange, 200, StatusHandler.body(address))
      }
      else -> throw ApiError(404, "not_found", "no such endpoint")
    }
  }

  private fun requireGet(exchange: HttpExchange) {
    if (exchange.requestMethod != "GET") {

      throw ApiError(405, "method_not_allowed", "only GET is allowed", mapOf("Allow" to "GET"))
    }
  }

  companion object {
    private const val POOL_SIZE = 4
    private const val ADDRESS = "127.0.0.1"
    private const val BEARER_PREFIX = "Bearer "
    private val ALLOWED_HOSTS = setOf("localhost", "127.0.0.1", "[::1]")

    /** The host name of a Host header value, without the port. IPv6 keeps its brackets. */
    private fun hostName(hostHeader: String): String {
      if (hostHeader.startsWith("[")) {

        val end = hostHeader.indexOf(']')
        return if (end < 0) hostHeader else hostHeader.substring(0, end + 1)
      }

      return hostHeader.substringBefore(':')
    }

    /** Binds to 127.0.0.1 on [port]; 0 picks a free port. Nothing is served until [start]. */
    @JvmStatic
    @JvmOverloads
    fun bind(port: Int, home: Path = Paths.get(System.getProperty("user.home"))): ApiServer {
      val http = HttpServer.create(InetSocketAddress(InetAddress.getByName(ADDRESS), port), 0)
      return ApiServer(http, home)
    }
  }
}
