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
import packetproxy.model.ConfigString
import packetproxy.util.Logging.log

/** 認証機能付きMCPツールの基底クラス */
abstract class AuthenticatedMCPTool : MCPTool {

  /** AccessTokenの検証を行う */
  @Throws(Exception::class)
  protected fun validateAccessToken(arguments: JsonObject) {
    // MCP clientから渡されたAccessTokenを取得
    if (!arguments.has("access_token")) {
      throw Exception(
        "access_token parameter is required. Please provide your PacketProxy access token from Settings."
      )
    }

    val providedToken = arguments.get("access_token").asString

    // サーバーは環境変数を読まない。空のトークンを通すと誰でもツールを呼べるので拒否する
    if (providedToken.trim().isEmpty()) {
      log("Empty access_token rejected")
      throw Exception(
        "access_token is empty. Set PACKETPROXY_ACCESS_TOKEN for scripts/mcp-http-bridge.js, or pass your PacketProxy access token."
      )
    }

    // PacketProxy設定からAccessTokenを取得
    val configuredToken = ConfigString("SharingConfigsAccessToken").getString()
    if (configuredToken.isEmpty()) {
      throw Exception(
        "Access token not configured in PacketProxy. Please enable 'Import/Export configs' in PacketProxy Settings and copy the generated access token."
      )
    }

    // トークンの照合
    if (configuredToken != providedToken) {
      log("Access token validation failed")
      throw Exception(
        "Invalid access token. Please check your access token from PacketProxy Settings > Import/Export configs section."
      )
    }

    log("Access token validation successful")
  }

  /** 設定済みAccessTokenを取得（HTTPリクエスト用） */
  @Throws(Exception::class)
  protected fun getConfiguredAccessToken(): String {
    val accessToken = ConfigString("SharingConfigsAccessToken").getString()
    if (accessToken.isEmpty()) {
      throw Exception("Access token not configured. Please enable config sharing in settings.")
    }
    return accessToken
  }

  /** 入力スキーマにaccess_tokenパラメータを追加 */
  protected fun addAccessTokenToSchema(schema: JsonObject): JsonObject {
    val accessTokenProp = JsonObject()
    accessTokenProp.addProperty("type", "string")
    accessTokenProp.addProperty(
      "description",
      "Access token for authentication. scripts/mcp-http-bridge.js fills it from PACKETPROXY_ACCESS_TOKEN when omitted or empty; the server rejects an empty token.",
    )
    schema.add("access_token", accessTokenProp)
    return schema
  }

  /** access_tokenをマスクした安全なargumentsの文字列表現を返す */
  protected fun getSafeArgumentsString(arguments: JsonObject): String {
    val safeArgs = arguments.deepCopy()
    if (safeArgs.has("access_token")) {
      safeArgs.addProperty("access_token", "****")
    }
    return safeArgs.toString()
  }

  /** サブクラスで実装する認証後の実際の処理 */
  @Throws(Exception::class)
  protected abstract fun executeAuthenticated(arguments: JsonObject): JsonObject

  /** 認証チェック付きでツールを実行 */
  @Throws(Exception::class)
  final override fun call(arguments: JsonObject): JsonObject {
    validateAccessToken(arguments)
    return executeAuthenticated(arguments)
  }
}
