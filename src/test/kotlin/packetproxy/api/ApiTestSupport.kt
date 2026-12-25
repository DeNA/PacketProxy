package packetproxy.api

import com.google.gson.JsonParser
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import packetproxy.model.Database

private val HTTP: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

/** Opens a new database under [home]; the database lives in the temporary directory. */
fun openTestDatabase(home: Path) {
  Database.getInstance().openAt(home.resolve("db/resources.sqlite3").toString())
}

fun tokenFilePath(home: Path, port: Int): Path = home.resolve(".packetproxy/api/$port.json")

fun tokenOf(home: Path, port: Int): String =
  JsonParser.parseString(Files.readString(tokenFilePath(home, port)))
    .asJsonObject
    .get("token")
    .asString

fun authHeader(token: String): Pair<String, String> = "Authorization" to "Bearer $token"

fun modeOf(path: Path): String = PosixFilePermissions.toString(Files.getPosixFilePermissions(path))

fun send(
  port: Int,
  method: String,
  path: String,
  vararg headers: Pair<String, String>,
): HttpResponse<String> {
  val builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
  headers.forEach { (name, value) -> builder.header(name, value) }
  builder.method(method, HttpRequest.BodyPublishers.noBody())
  return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString())
}

/**
 * Sends GET /v1/status with the given Host header over a raw socket, since HttpClient does not let
 * a test choose the Host header. Returns the status code and the body.
 */
fun sendRaw(port: Int, hostHeader: String, token: String): Pair<Int, String> {
  Socket(InetAddress.getByName("127.0.0.1"), port).use { socket ->
    val request =
      "GET /v1/status HTTP/1.1\r\n" +
        "Host: $hostHeader\r\n" +
        "Authorization: Bearer $token\r\n" +
        "Connection: close\r\n\r\n"
    socket.getOutputStream().write(request.toByteArray(StandardCharsets.US_ASCII))
    val response = socket.getInputStream().readBytes().toString(StandardCharsets.UTF_8)
    val status = response.substringBefore("\r\n").split(" ")[1].toInt()
    return status to response.substringAfter("\r\n\r\n")
  }
}
