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
import com.google.gson.JsonParser
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64

/**
 * The file that tells a client the API port and the token to send.
 *
 * [write] replaces the file in one step, so it never exists with wider permissions. [delete]
 * removes the file only while it still holds [token].
 */
class ApiTokenFile(
  private val port: Int,
  private val token: String,
  home: Path = Paths.get(System.getProperty("user.home")),
) {
  private val dir: Path = home.resolve(".packetproxy").resolve("api")
  val path: Path = dir.resolve("$port.json")

  fun write() {
    Files.createDirectories(dir)
    val posix = supportsPosix(dir)
    if (posix) {

      Files.setPosixFilePermissions(dir, OWNER_ALL)
    }

    val content = GSON.toJson(TokenFileContent(port, ProcessHandle.current().pid(), token))
    val tmp =
      if (posix) {
        Files.createTempFile(dir, "$port-", ".tmp", PosixFilePermissions.asFileAttribute(OWNER_RW))
      } else {
        Files.createTempFile(dir, "$port-", ".tmp")
      }
    try {

      Files.writeString(tmp, content, StandardCharsets.UTF_8)
      Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: Exception) {

      Files.deleteIfExists(tmp)
      throw e
    }
  }

  fun delete() {
    val text =
      try {
        Files.readString(path, StandardCharsets.UTF_8)
      } catch (e: NoSuchFileException) {
        return
      }
    if (storedToken(text) == token) {

      Files.deleteIfExists(path)
    }
  }

  private fun storedToken(text: String): String? =
    try {
      JsonParser.parseString(text).asJsonObject.get("token")?.asString
    } catch (e: RuntimeException) {
      null
    }

  companion object {
    private val GSON: Gson = GsonBuilder().disableHtmlEscaping().create()
    private val RANDOM = SecureRandom()
    private val OWNER_RW = PosixFilePermissions.fromString("rw-------")
    private val OWNER_ALL = PosixFilePermissions.fromString("rwx------")

    /** A new token for every start: 32 random bytes in URL-safe Base64 without padding. */
    @JvmStatic
    fun newToken(): String {
      val bytes = ByteArray(32)
      RANDOM.nextBytes(bytes)
      return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun supportsPosix(dir: Path): Boolean =
      dir.fileSystem.supportedFileAttributeViews().contains("posix")
  }
}

private data class TokenFileContent(val port: Int, val pid: Long, val token: String)
