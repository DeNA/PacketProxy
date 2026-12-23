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

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.PrintStream
import java.nio.file.Path

internal const val EXIT_OK = 0
internal const val EXIT_FAILURE = 1
internal const val EXIT_USAGE = 2
internal const val EXIT_UNREACHABLE = 3

private const val DEFAULT_API_PORT = 32351

private val USAGE =
  """
    Usage:
      packetproxyctl status [--json] [--api-port N]
      packetproxyctl --help

    Options:
      --json        print the API response body as it is
      --api-port N  API port of PacketProxy in server mode (default 32351)
      -h, --help    show this help
    """
    .trimIndent() + "\n"

/** Ends a command with [exitCode]. [message] is written to stderr. */
internal class CtlException(val exitCode: Int, message: String) : Exception(message)

private sealed interface Command {
  data object Help : Command

  data object Status : Command
}

private class Invocation(val command: Command, val json: Boolean, val apiPort: Int)

private class ListenPort(val id: Long, val enabled: Boolean, val type: String, val port: Long)

private class StatusView(
  val version: String,
  val pid: Long,
  val database: String,
  val address: String,
  val port: Long,
  val listenPorts: List<ListenPort>,
)

/** The packetproxyctl command. [home] is the directory that holds ".packetproxy". */
class Ctl(private val home: Path, private val out: PrintStream, private val err: PrintStream) {
  /** Runs the command for [args] (without the program name) and returns the exit code. */
  fun run(args: List<String>): Int =
    try {
      execute(parse(args))
    } catch (e: CtlException) {
      err.print("packetproxyctl: ${e.message}\n")
      if (e.exitCode == EXIT_USAGE) {
        err.print(USAGE)
      }
      e.exitCode
    }

  private fun execute(invocation: Invocation): Int {
    when (val command = invocation.command) {
      Command.Help -> out.print(USAGE)
      Command.Status -> {
        val body = ApiClient(home, invocation.apiPort).get("/v1/status")
        val status = parseStatus(body)
        if (invocation.json) {
          out.print(body + "\n")
        } else {
          out.print(statusText(status))
        }
      }
    }
    return EXIT_OK
  }

  private fun parse(args: List<String>): Invocation {
    val positional = mutableListOf<String>()
    val options = mutableMapOf<String, String>()
    var json = false
    var help = false
    var index = 0
    while (index < args.size) {
      val arg = args[index++]
      if (!arg.startsWith("-") || arg == "-") {
        positional.add(arg)
        continue
      }
      val isLong = arg.startsWith("--")
      val name = if (isLong) arg.substringBefore('=') else arg
      val inline = if (isLong && arg.contains('=')) arg.substringAfter('=') else null
      if (inline != null && name in FLAG_OPTIONS) {
        throw usage("$name takes no value")
      }
      when (name) {
        "-h",
        "--help" -> help = true
        "--json" -> json = true
        "--api-port" -> {
          if (name in options) {
            throw usage("$name is given more than once")
          }
          val value = inline ?: args.getOrNull(index++) ?: throw usage("$name needs a value")
          options[name] = value
        }
        else -> throw usage("unknown option: $arg")
      }
    }
    if (help) {
      return Invocation(Command.Help, json, DEFAULT_API_PORT)
    }

    val apiPort =
      options["--api-port"]?.let {
        parseNumber("--api-port", it, 1, 65535, "an integer from 1 to 65535").toInt()
      } ?: DEFAULT_API_PORT
    val command =
      when (positional.firstOrNull()) {
        null -> throw usage("no command given")
        "status" -> {
          if (positional.size != 1) {
            throw usage("status takes no arguments")
          }
          Command.Status
        }
        else -> throw usage("unknown command: ${positional[0]}")
      }
    return Invocation(command, json, apiPort)
  }

  private fun parseNumber(
    name: String,
    text: String,
    min: Long,
    max: Long,
    expected: String,
  ): Long {
    val value = if (text.isNotEmpty() && text.all { it in '0'..'9' }) text.toLongOrNull() else null
    if (value == null || value < min || value > max) {
      throw usage("$name must be $expected")
    }
    return value
  }

  private fun statusText(status: StatusView): String {
    val ports = Table(listOf("ID", "ENABLED", "TYPE", "PORT"), rightAligned = setOf(0, 3))
    status.listenPorts.forEach {
      ports.addRow(listOf(it.id.toString(), it.enabled.toString(), it.type, it.port.toString()))
    }
    val lines =
      listOf(
        "version: ${neutralizeControls(status.version)}",
        "pid: ${status.pid}",
        "database: ${neutralizeControls(status.database)}",
        "api: ${neutralizeControls(status.address)}:${status.port}",
      )
    return lines.joinToString(separator = "") { it + "\n" } + "\n" + ports.render()
  }

  private companion object {
    val FLAG_OPTIONS = setOf("-h", "--help", "--json")
  }
}

private fun usage(message: String): CtlException =
  CtlException(EXIT_USAGE, neutralizeControls(message))

private fun parseStatus(body: String): StatusView {
  val root = parseObject(body)
  val api = root.objectField("api")
  val ports =
    root.arrayField("listen_ports").map { element ->
      val item = element.asObject()
      ListenPort(
        id = item.numberField("id"),
        enabled = item.booleanField("enabled"),
        type = item.stringField("type"),
        port = item.numberField("port"),
      )
    }
  return StatusView(
    version = root.stringField("version"),
    pid = root.numberField("pid"),
    database = root.stringField("database"),
    address = api.stringField("address"),
    port = api.numberField("port"),
    listenPorts = ports,
  )
}

private fun unreadable(): CtlException =
  CtlException(EXIT_FAILURE, "unreadable response from the API")

private fun parseObject(body: String): JsonObject {
  val element =
    try {
      JsonParser.parseString(body)
    } catch (e: JsonParseException) {
      throw unreadable()
    }
  return element.asObject()
}

private fun JsonElement.asObject(): JsonObject =
  if (isJsonObject) asJsonObject else throw unreadable()

private fun JsonObject.field(key: String): JsonElement =
  get(key)?.takeUnless { it.isJsonNull } ?: throw unreadable()

private fun JsonObject.objectField(key: String): JsonObject = field(key).asObject()

private fun JsonObject.arrayField(key: String): JsonArray =
  field(key).takeIf { it.isJsonArray }?.asJsonArray ?: throw unreadable()

private fun JsonObject.stringField(key: String): String = field(key).stringValue()

private fun JsonObject.numberField(key: String): Long = field(key).numberValue()

private fun JsonObject.booleanField(key: String): Boolean {
  val element = field(key)
  return if (element.isJsonPrimitive && element.asJsonPrimitive.isBoolean) {
    element.asBoolean
  } else {
    throw unreadable()
  }
}

private fun JsonElement.stringValue(): String =
  if (isJsonPrimitive && asJsonPrimitive.isString) asString else throw unreadable()

private fun JsonElement.numberValue(): Long {
  if (!isJsonPrimitive || !asJsonPrimitive.isNumber) {
    throw unreadable()
  }
  return asString.toLongOrNull() ?: throw unreadable()
}
