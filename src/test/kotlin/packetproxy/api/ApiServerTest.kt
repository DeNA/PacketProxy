package packetproxy.api

import com.google.gson.JsonParser
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import packetproxy.common.AppVersion
import packetproxy.model.ListenPort
import packetproxy.model.ListenPorts

class ApiServerTest {
  @TempDir lateinit var home: Path
  private lateinit var server: ApiServer
  private lateinit var token: String

  @BeforeEach
  fun setUp() {
    openTestDatabase(home)
    server = ApiServer.bind(0, home)
    server.start()
    token = tokenOf(home, server.port)
  }

  @AfterEach
  fun tearDown() {
    server.close()
  }

  @Test
  fun everyRequestNeedsTheBearerToken() {
    val statuses =
      listOf(
        send(server.port, "GET", "/v1/status").statusCode(),
        send(server.port, "GET", "/v1/status", "Authorization" to "Bearer wrong").statusCode(),
        send(server.port, "GET", "/v1/status", authHeader(token)).statusCode(),
      )
    assertThat(statuses).isEqualTo(listOf(401, 401, 200))
  }

  @Test
  fun anOriginHeaderIsForbiddenEvenWithTheToken() {
    val response =
      send(server.port, "GET", "/v1/status", authHeader(token), "Origin" to "https://example.com")
    assertThat(response.statusCode() to response.body())
      .isEqualTo(
        403 to
          """{"error":{"code":"forbidden_origin","message":"requests with an Origin header are not allowed"}}"""
      )
  }

  @Test
  fun aForeignHostIsForbiddenEvenWithTheToken() {
    assertThat(sendRaw(server.port, "evil.example.com:${server.port}", token))
      .isEqualTo(
        403 to """{"error":{"code":"forbidden_host","message":"the Host header is not allowed"}}"""
      )
  }

  @Test
  fun localHostNamesWithAPortAreAllowed() {
    val statuses =
      listOf("localhost", "127.0.0.1", "[::1]").map {
        sendRaw(server.port, "$it:${server.port}", token).first
      }
    assertThat(statuses).isEqualTo(listOf(200, 200, 200))
  }

  @Test
  fun servesOnlyOnTheLoopbackAddress() {
    assertThat(server.address)
      .isEqualTo(InetSocketAddress(InetAddress.getByName("127.0.0.1"), server.port))
  }

  @Test
  fun aSecondServerOnTheSamePortFailsAndLeavesTheTokenFileAlone() {
    val before = Files.readString(tokenFilePath(home, server.port))
    assertThatThrownBy { ApiServer.bind(server.port, home) }.isInstanceOf(BindException::class.java)
    assertThat(Files.readString(tokenFilePath(home, server.port))).isEqualTo(before)
  }

  @Test
  fun closeRemovesTheTokenFileAndCanBeCalledTwice() {
    val path = tokenFilePath(home, server.port)
    server.close()
    server.close()
    assertThat(Files.exists(path)).isFalse()
  }

  @Test
  fun unknownPathsAreNotFoundAndOtherMethodsAreNotAllowed() {
    val notFound = send(server.port, "GET", "/v1/nothing", authHeader(token))
    val notAllowed = send(server.port, "POST", "/v1/status", authHeader(token))
    assertThat(
        listOf(
          notFound.statusCode(),
          notFound.body(),
          notAllowed.statusCode(),
          notAllowed.headers().firstValue("Allow").orElse(""),
          notAllowed.body(),
        )
      )
      .isEqualTo(
        listOf(
          404,
          """{"error":{"code":"not_found","message":"no such endpoint"}}""",
          405,
          "GET",
          """{"error":{"code":"method_not_allowed","message":"only GET is allowed"}}""",
        )
      )
  }

  @Test
  fun statusDescribesTheInstanceAndEveryListenPort() {
    ListenPorts.getInstance().create(ListenPort(18080, ListenPort.TYPE.HTTP_PROXY))
    ListenPorts.getInstance()
      .create(ListenPort(18081, ListenPort.TYPE.HTTP_PROXY).apply { setEnabled() })
    val body = send(server.port, "GET", "/v1/status", authHeader(token)).body()
    val expected =
      """{"version":"${AppVersion.get()}","pid":${ProcessHandle.current().pid()},""" +
        """"database":"${home.resolve("db/resources.sqlite3").toAbsolutePath()}",""" +
        """"api":{"address":"127.0.0.1","port":${server.port}},""" +
        """"listen_ports":[""" +
        """{"id":1,"enabled":false,"type":"HTTP_PROXY","port":18080},""" +
        """{"id":2,"enabled":true,"type":"HTTP_PROXY","port":18081}]}"""
    assertThat(JsonParser.parseString(body)).isEqualTo(JsonParser.parseString(expected))
  }
}
