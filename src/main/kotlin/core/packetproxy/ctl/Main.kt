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

import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Paths
import kotlin.system.exitProcess

fun main(args: Array<String>) {
  val out = PrintStream(FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8)
  val err = PrintStream(FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8)
  val home = Paths.get(System.getProperty("user.home"))
  val code = Ctl(home, out, err).run(args.toList())

  out.flush()
  err.flush()
  exitProcess(code)
}
