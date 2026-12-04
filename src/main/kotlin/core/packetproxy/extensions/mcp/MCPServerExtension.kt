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
package packetproxy.extensions.mcp

import com.google.gson.JsonObject
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import packetproxy.model.Extension
import packetproxy.util.Logging.log

class MCPServerExtension : Extension {

  private var server: MCPServer? = null
  private var httpServer: HttpServer? = null
  private var logArea: JTextArea? = null
  private lateinit var startButton: JButton
  private lateinit var stopButton: JButton
  private lateinit var maskTokenCheckBox: JCheckBox
  private var isRunning = false
  private val logMessages: MutableList<String> = java.util.ArrayList()

  constructor() : super() {
    this.setName("MCP Server")
  }

  @Throws(Exception::class)
  constructor(name: String, path: String) : super(name, path) {
    this.setName("MCP Server")
  }

  @Throws(Exception::class)
  override fun createPanel(): JComponent {
    val panel = JPanel()
    panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)

    // Status panel
    val statusPanel = JPanel()
    statusPanel.layout = BoxLayout(statusPanel, BoxLayout.X_AXIS)
    statusPanel.add(JLabel("MCP Server Status: "))

    startButton = JButton("Start Server")
    stopButton = JButton("Stop Server")
    stopButton.isEnabled = false

    maskTokenCheckBox = JCheckBox("Mask access_token in logs", true)
    maskTokenCheckBox.toolTipText =
      "When enabled, access_token values are masked with asterisks in log display"
    maskTokenCheckBox.border = javax.swing.BorderFactory.createEmptyBorder(0, 15, 0, 0)
    maskTokenCheckBox.addActionListener { refreshLogDisplay() }

    startButton.addActionListener { startServer() }

    stopButton.addActionListener { stopServer() }

    statusPanel.add(startButton)
    statusPanel.add(stopButton)
    statusPanel.add(maskTokenCheckBox)

    // Log area
    val logArea = JTextArea(20, 80)
    this.logArea = logArea
    logArea.isEditable = false
    val scrollPane = JScrollPane(logArea)

    panel.add(statusPanel)
    panel.add(JLabel("Server Logs:"))
    panel.add(scrollPane)

    return panel
  }

  override fun historyClickHandler(): JMenuItem? {
    return null // MCP Serverは右クリックメニューに追加しない
  }

  private fun startServer() {
    if (isRunning) {
      return
    }

    try {
      server = MCPServer { message -> addLog(message) }

      // Start HTTP server for MCP
      val httpServer = HttpServer.create(InetSocketAddress(HTTP_PORT), 0)
      this.httpServer = httpServer
      httpServer.createContext("/mcp", MCPHttpHandler())
      httpServer.executor = null // creates a default executor
      httpServer.start()

      val serverThread = Thread {
        try {
          server!!.run()
        } catch (e: Exception) {
          addLog("Server error: " + e.message)
          e.printStackTrace()
        }
      }
      serverThread.isDaemon = true
      serverThread.start()

      isRunning = true
      startButton.isEnabled = false
      stopButton.isEnabled = true
      addLog("MCP Server started")
      addLog("HTTP endpoint available at http://localhost:$HTTP_PORT/mcp")
      log("MCP Server started with HTTP endpoint on port $HTTP_PORT")
    } catch (e: Exception) {
      addLog("Failed to start server: " + e.message)
      e.printStackTrace()
    }
  }

  private fun stopServer() {
    if (!isRunning) {
      return
    }

    try {
      if (server != null) {
        server!!.stop()
        server = null
      }

      if (httpServer != null) {
        httpServer!!.stop(0)
        httpServer = null
      }

      isRunning = false
      startButton.isEnabled = true
      stopButton.isEnabled = false
      addLog("MCP Server stopped")
      log("MCP Server stopped")
    } catch (e: Exception) {
      addLog("Failed to stop server: " + e.message)
      e.printStackTrace()
    }
  }

  private fun addLog(message: String) {
    synchronized(logMessages) { logMessages.add(message) }
    if (logArea != null) {
      javax.swing.SwingUtilities.invokeLater {
        val displayMessage = if (maskTokenCheckBox.isSelected) maskAccessToken(message) else message
        logArea!!.append("[" + java.util.Date() + "] " + displayMessage + "\n")
        logArea!!.caretPosition = logArea!!.document.length
      }
    }
  }

  private fun refreshLogDisplay() {
    if (logArea != null) {
      javax.swing.SwingUtilities.invokeLater {
        logArea!!.text = ""
        synchronized(logMessages) {
          for (message in logMessages) {
            val displayMessage =
              if (maskTokenCheckBox.isSelected) maskAccessToken(message) else message
            logArea!!.append("[" + java.util.Date() + "] " + displayMessage + "\n")
          }
        }
        logArea!!.caretPosition = logArea!!.document.length
      }
    }
  }

  private fun maskAccessToken(message: String): String {
    // Pattern to match "access_token":"value" or "access_token": "value" or
    // access_token=value
    return message.replace(
      Regex("""(?i)("?access_token"?\s*[:=]\s*"?)([^"\s&,}]+)("?)"""),
      "\$1****\$3",
    )
  }

  // HTTP handler for MCP requests
  private inner class MCPHttpHandler : HttpHandler {
    @Throws(IOException::class)
    override fun handle(exchange: HttpExchange) {
      addLog("Received HTTP request: " + exchange.requestMethod + " " + exchange.requestURI)

      // Enable CORS
      exchange.responseHeaders.add("Access-Control-Allow-Origin", "*")
      exchange.responseHeaders.add("Access-Control-Allow-Methods", "POST, OPTIONS")
      exchange.responseHeaders.add("Access-Control-Allow-Headers", "Content-Type")

      if ("OPTIONS" == exchange.requestMethod) {
        exchange.sendResponseHeaders(200, 0)
        exchange.responseBody.close()
        return
      }

      if ("POST" != exchange.requestMethod) {
        val response = "Only POST method is supported"
        exchange.sendResponseHeaders(405, response.length.toLong())
        val os: OutputStream = exchange.responseBody
        os.write(response.toByteArray(Charset.defaultCharset()))
        os.close()
        return
      }

      try {
        // Read request body
        val inputStream: InputStream = exchange.requestBody
        val requestBody = String(inputStream.readAllBytes(), StandardCharsets.UTF_8)
        addLog("Request body: $requestBody")

        // Process MCP request if server is available
        val responseBody: String
        if (server != null) {
          responseBody =
            try {
              val request: JsonObject =
                com.google.gson.JsonParser.parseString(requestBody).asJsonObject
              val result = server!!.processTestRequest(request)
              val body = result.toString()
              addLog("Response: $body")
              body
            } catch (e: Exception) {
              addLog("Error processing request: " + e.message)
              "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32603,\"message\":\"Internal error: " +
                e.message +
                "\"},\"id\":null}"
            }
        } else {
          responseBody =
            "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32002,\"message\":\"Server not available\"},\"id\":null}"
        }

        // Send response
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(
          200,
          responseBody.toByteArray(StandardCharsets.UTF_8).size.toLong(),
        )
        val os: OutputStream = exchange.responseBody
        os.write(responseBody.toByteArray(StandardCharsets.UTF_8))
        os.close()
      } catch (e: Exception) {
        addLog("HTTP handler error: " + e.message)
        val errorResponse =
          "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32700,\"message\":\"Parse error\"},\"id\":null}"
        exchange.sendResponseHeaders(500, errorResponse.length.toLong())
        val os: OutputStream = exchange.responseBody
        os.write(errorResponse.toByteArray(Charset.defaultCharset()))
        os.close()
      }
    }
  }

  companion object {
    private const val HTTP_PORT = 8765
  }
}
