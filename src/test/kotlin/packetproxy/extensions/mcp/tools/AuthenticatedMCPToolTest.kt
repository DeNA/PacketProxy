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

import com.google.gson.JsonObject
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class AuthenticatedMCPToolTest {
  private class EchoTool : AuthenticatedMCPTool() {
    override val name: String = "echo"

    override val description: String = "echo"

    override val inputSchema: JsonObject = JsonObject()

    override fun executeAuthenticated(arguments: JsonObject): JsonObject = JsonObject()
  }

  private fun argsWithToken(token: String): JsonObject {
    val args = JsonObject()
    args.addProperty("access_token", token)

    return args
  }

  @Test
  fun call_rejectsEmptyToken() {
    assertThatThrownBy { EchoTool().call(argsWithToken("")) }.hasMessageContaining("empty")
  }

  @Test
  fun call_rejectsBlankToken() {
    assertThatThrownBy { EchoTool().call(argsWithToken("   ")) }.hasMessageContaining("empty")
  }

  @Test
  fun call_rejectsMissingToken() {
    assertThatThrownBy { EchoTool().call(JsonObject()) }.hasMessageContaining("required")
  }
}
