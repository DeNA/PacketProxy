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

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

private const val TOKEN = "example-token-0123"

private data class Outcome(val code: Int, val stdout: String, val stderr: String)

private data class Reply(val status: Int, val body: String)

/** What the stub server saw in one request. */
private data class Seen(val target: String, val authorization: String?, val origin: String?)

private class Stub(val port: Int, val requests: List<Seen>)

private val USAGE_TEXT =
  listOf(
      "Usage:",
      "  packetproxyctl status [--json] [--api-port N]",
      "  packetproxyctl --help",
      "",
      "Options:",
      "  --json        print the API response body as it is",
      "  --api-port N  API port of PacketProxy in server mode (default 32351)",
      "  -h, --help    show this help",
    )
    .joinToString(separator = "\n", postfix = "\n")

private val STATUS_TEXT =
  listOf(
      "version: 0.0.0-example",
      "pid: 4242",
      "database: example.sqlite3",
      "api: 127.0.0.1:32351",
      "",
      "ID  ENABLED  TYPE        PORT",
      " 1  true     HTTP_PROXY  8080",
      " 2  false    SOCKS       1080",
    )
    .joinToString(separator = "\n", postfix = "\n")

private val STATUS_BODY =
  """
    {"version":"0.0.0-example","pid":4242,"database":"example.sqlite3",
     "api":{"address":"127.0.0.1","port":32351},
     "listen_ports":[{"id":1,"enabled":true,"type":"HTTP_PROXY","port":8080},
                     {"id":2,"enabled":false,"type":"SOCKS","port":1080}]}
    """
    .trimIndent()

private fun unreachableMessage(port: Any, reason: String): String =
  "packetproxyctl: PacketProxy does not seem to be running in server mode on port $port " +
    "($reason).\n" +
    "Start PacketProxy with --server, or pass the port it uses with --api-port.\n"

class CtlTest {
  @TempDir lateinit var home: Path

  private val servers = mutableListOf<HttpServer>()

  @AfterEach
  fun stopServers() {
    servers.forEach { it.stop(0) }
  }

  @Test
  fun jsonPrintsBodyUnchanged() {
    val stub = startStub { Reply(200, STATUS_BODY) }
    writeConnectionFile(stub.port)

    val outcome = runArgs("status", "--json", "--api-port", stub.port.toString())

    assertThat(outcome).isEqualTo(Outcome(0, STATUS_BODY + "\n", ""))
  }

  @Test
  fun authorizationIsSentAndOriginIsNot() {
    val stub = startStub { Reply(200, STATUS_BODY) }
    writeConnectionFile(stub.port)

    runArgs("status", "--api-port", stub.port.toString())

    assertThat(stub.requests).isEqualTo(listOf(Seen("/v1/status", "Bearer $TOKEN", null)))
  }

  @Test
  fun statusOutput() {
    val stub = startStub { Reply(200, STATUS_BODY) }
    writeConnectionFile(stub.port)

    val outcome = runArgs("status", "--api-port", stub.port.toString())

    assertThat(outcome).isEqualTo(Outcome(0, STATUS_TEXT, ""))
  }

  @Test
  fun controlCharactersInStatusValuesAreReplaced() {
    val body =
      """
        {"version":"0.0.0-example\u001b[31m","pid":4242,"database":"example.sqlite3",
         "api":{"address":"127.0.0.1","port":32351},
         "listen_ports":[{"id":1,"enabled":true,"type":"HTTP_PROXY\u0007","port":8080},
                         {"id":2,"enabled":false,"type":"SOCKS","port":1080}]}
        """
        .trimIndent()
    val stub = startStub { Reply(200, body) }
    writeConnectionFile(stub.port)

    val outcome = runArgs("status", "--api-port", stub.port.toString())

    assertThat(outcome)
      .isEqualTo(
        Outcome(
          0,
          listOf(
              "version: 0.0.0-example?[31m",
              "pid: 4242",
              "database: example.sqlite3",
              "api: 127.0.0.1:32351",
              "",
              "ID  ENABLED  TYPE         PORT",
              " 1  true     HTTP_PROXY?  8080",
              " 2  false    SOCKS        1080",
            )
            .joinToString(separator = "\n", postfix = "\n"),
          "",
        )
      )
  }

  @Test
  fun unauthorizedIsExitOneWithHint() {
    val stub = startStub {
      Reply(401, """{"error":{"code":"unauthorized","message":"invalid token"}}""")
    }
    writeConnectionFile(stub.port)

    val outcome = runArgs("status", "--api-port", stub.port.toString())

    assertThat(outcome)
      .isEqualTo(
        Outcome(
          1,
          "",
          "packetproxyctl: unauthorized (HTTP 401): invalid token\n" +
            "hint: the connection file may be out of date; start PacketProxy in " +
            "server mode again.\n",
        )
      )
  }

  @Test
  fun serverErrorIsExitOne() {
    val stub = startStub {
      Reply(500, """{"error":{"code":"internal","message":"database is busy"}}""")
    }
    writeConnectionFile(stub.port)

    val outcome = runArgs("status", "--api-port", stub.port.toString())

    assertThat(outcome)
      .isEqualTo(Outcome(1, "", "packetproxyctl: internal (HTTP 500): database is busy\n"))
  }

  @Test
  fun nonJsonSuccessIsExitOne() {
    val stub = startStub { Reply(200, "not json") }
    writeConnectionFile(stub.port)

    val outcome = runArgs("status", "--api-port", stub.port.toString())

    assertThat(outcome)
      .isEqualTo(Outcome(1, "", "packetproxyctl: unreadable response from the API\n"))
  }

  @Test
  fun misuseIsExitTwoWithUsage() {
    val cases =
      listOf(
        listOf<String>() to "no command given",
        listOf("foo") to "unknown command: foo",
        listOf("--frobnicate") to "unknown option: --frobnicate",
        listOf("history", "list") to "unknown command: history",
        listOf("status", "extra") to "status takes no arguments",
        listOf("status", "--limit", "5") to "unknown option: --limit",
        listOf("status", "--json=1") to "--json takes no value",
        listOf("status", "--api-port", "0") to "--api-port must be an integer from 1 to 65535",
        listOf("status", "--api-port", "65536") to "--api-port must be an integer from 1 to 65535",
        listOf("status", "--api-port") to "--api-port needs a value",
        listOf("status", "--api-port", "1", "--api-port", "2") to
          "--api-port is given more than once",
      )

    val outcomes = cases.map { (args, _) -> runArgs(*args.toTypedArray()) }

    assertThat(outcomes)
      .isEqualTo(
        cases.map { (_, message) -> Outcome(2, "", "packetproxyctl: $message\n$USAGE_TEXT") }
      )
  }

  @Test
  fun missingConnectionFileIsExitThree() {
    val outcome = runArgs("status")

    assertThat(outcome).isEqualTo(Outcome(3, "", unreachableMessage(32351, "no connection file")))
  }

  @Test
  fun malformedConnectionFileIsExitThree() {
    val malformed = listOf("not json", "[]", """{"port":32351,"pid":4242}""")

    val outcomes =
      malformed.map { text ->
        writeConnectionFile(32351, text)
        runArgs("status")
      }

    assertThat(outcomes)
      .isEqualTo(
        malformed.map { Outcome(3, "", unreachableMessage(32351, "connection file is malformed")) }
      )
  }

  @Test
  fun closedPortIsExitThree() {
    // The port is random, so it is replaced with a fixed word before the comparison.
    val port = ServerSocket(0).use { it.localPort }
    writeConnectionFile(port)

    val outcome = runArgs("status", "--api-port", port.toString())

    assertThat(
        Outcome(outcome.code, outcome.stdout, outcome.stderr.replace(port.toString(), "PORT"))
      )
      .isEqualTo(Outcome(3, "", unreachableMessage("PORT", "connection refused")))
  }

  @Test
  fun tokenNeverAppearsInOutput() {
    val stub = startStub { Reply(200, STATUS_BODY) }
    writeConnectionFile(stub.port)
    val port = stub.port.toString()

    val outputs =
      listOf(runArgs("status", "--api-port", port), runArgs("status", "--json", "--api-port", port))

    assertThat(outputs.any { it.stdout.contains(TOKEN) || it.stderr.contains(TOKEN) }).isFalse()
  }

  @Test
  fun apiPortWithEqualsAndWithSeparateValueAreEquivalent() {
    val stub = startStub { Reply(200, STATUS_BODY) }
    writeConnectionFile(stub.port)
    val port = stub.port.toString()

    val withEquals = runArgs("status", "--api-port=$port")
    val separate = runArgs("status", "--api-port", port)

    assertThat(listOf(withEquals, separate))
      .isEqualTo(listOf(Outcome(0, STATUS_TEXT, ""), Outcome(0, STATUS_TEXT, "")))
  }

  @Test
  fun helpPrintsUsageToStdout() {
    val outcome = runArgs("status", "--help")

    assertThat(outcome).isEqualTo(Outcome(0, USAGE_TEXT, ""))
  }

  private fun runArgs(vararg args: String): Outcome {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val code =
      Ctl(
          home,
          PrintStream(out, true, StandardCharsets.UTF_8),
          PrintStream(err, true, StandardCharsets.UTF_8),
        )
        .run(args.toList())
    return Outcome(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8))
  }

  private fun writeConnectionFile(
    port: Int,
    text: String = """{"port":$port,"pid":4242,"token":"$TOKEN"}""",
  ) {
    val dir = Files.createDirectories(home.resolve(".packetproxy").resolve("api"))
    Files.writeString(dir.resolve("$port.json"), text)
  }

  private fun startStub(respond: (String) -> Reply): Stub {
    val requests = CopyOnWriteArrayList<Seen>()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { exchange ->
      val target = exchange.requestURI.toString()
      requests.add(
        Seen(
          target,
          exchange.requestHeaders.getFirst("Authorization"),
          exchange.requestHeaders.getFirst("Origin"),
        )
      )
      val reply = respond(target)
      val bytes = reply.body.toByteArray(StandardCharsets.UTF_8)
      exchange.responseHeaders.add("Content-Type", "application/json")
      exchange.sendResponseHeaders(reply.status, bytes.size.toLong())
      exchange.responseBody.use { it.write(bytes) }
    }
    server.start()
    servers.add(server)
    return Stub(server.address.port, requests)
  }
}
