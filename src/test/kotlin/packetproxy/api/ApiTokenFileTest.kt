package packetproxy.api

import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ApiTokenFileTest {
  @TempDir lateinit var home: Path

  @Test
  fun writesAnOwnerOnlyFileAndTightensAnExistingDirectory() {
    val dir = home.resolve(".packetproxy/api")
    Files.createDirectories(dir)
    Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"))
    val file = ApiTokenFile(8888, "example-token", home)
    file.write()
    assertThat(listOf(modeOf(dir), modeOf(file.path))).isEqualTo(listOf("rwx------", "rw-------"))
  }

  @Test
  fun theFileHoldsThePortPidAndToken() {
    val file = ApiTokenFile(8888, "example-token", home)
    file.write()
    assertThat(JsonParser.parseString(Files.readString(file.path)))
      .isEqualTo(
        JsonParser.parseString(
          """{"port":8888,"pid":${ProcessHandle.current().pid()},"token":"example-token"}"""
        )
      )
  }

  @Test
  fun deleteRemovesOnlyTheFileWithItsOwnToken() {
    val file = ApiTokenFile(8888, "first-token", home)
    file.write()
    ApiTokenFile(8888, "second-token", home).delete()
    val afterOtherToken = Files.exists(file.path)
    ApiTokenFile(8888, "first-token", home).delete()
    val afterOwnToken = Files.exists(file.path)
    assertThat(listOf(afterOtherToken, afterOwnToken)).isEqualTo(listOf(true, false))
  }

  @Test
  fun deleteOfAMissingFileIsNotAnError() {
    assertThatCode { ApiTokenFile(9999, "example-token", home).delete() }.doesNotThrowAnyException()
  }

  @Test
  fun newTokensAreUrlSafeBase64OfThirtyTwoBytes() {
    val tokens = listOf(ApiTokenFile.newToken(), ApiTokenFile.newToken())
    assertThat(tokens.map { it.length to it.matches(Regex("[A-Za-z0-9_-]+")) })
      .isEqualTo(listOf(43 to true, 43 to true))
  }
}
