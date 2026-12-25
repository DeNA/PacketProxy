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

import java.net.BindException
import java.util.concurrent.CountDownLatch
import kotlin.system.exitProcess
import packetproxy.AppInitializer
import packetproxy.util.Logging

/** Runs PacketProxy without a GUI and serves the API until Ctrl+C or SIGTERM. */
object ServerMode {
  @JvmStatic
  fun run(apiPort: Int) {
    val api =
      try {
        ApiServer.bind(apiPort)
      } catch (e: BindException) {

        Logging.err("API port $apiPort is already in use")
        exitProcess(1)
      }

    Runtime.getRuntime().addShutdownHook(Thread { api.close() })

    try {
      AppInitializer.initServer()
      AppInitializer.initComponents()
      api.start()
    } catch (e: Exception) {

      Logging.errWithStackTrace(e)
      exitProcess(1)
    }

    Logging.log(
      "Server mode is running. API: http://127.0.0.1:$apiPort, connection file: ${api.tokenFilePath()}. Press Ctrl+C to stop."
    )

    CountDownLatch(1).await()
  }
}
