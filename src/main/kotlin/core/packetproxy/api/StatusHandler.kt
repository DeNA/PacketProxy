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

import java.net.InetSocketAddress
import packetproxy.common.AppVersion
import packetproxy.model.Database
import packetproxy.model.ListenPorts

internal data class StatusBody(
  val version: String,
  val pid: Long,
  val database: String,
  val api: ApiAddressBody,
  val listen_ports: List<ListenPortBody>,
)

internal data class ApiAddressBody(val address: String, val port: Int)

internal data class ListenPortBody(
  val id: Int,
  val enabled: Boolean,
  val type: String,
  val port: Int,
)

/** Answers GET /v1/status. */
internal object StatusHandler {
  fun body(address: InetSocketAddress): StatusBody {
    val ports =
      ListenPorts.getInstance().queryAll().map {
        ListenPortBody(it.id, it.isEnabled, it.type.name, it.port)
      }

    return StatusBody(
      version = AppVersion.get(),
      pid = ProcessHandle.current().pid(),
      database = Database.getInstance().databasePath.toAbsolutePath().toString(),
      api = ApiAddressBody(address.address.hostAddress, address.port),
      listen_ports = ports,
    )
  }
}
