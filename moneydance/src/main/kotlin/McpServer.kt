package com.moneydance.modules.features.moneylens

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.moneydance.modules.features.moneylens.resources.MoneydanceResources
import com.moneydance.modules.features.moneylens.tools.CreateTransactionsTool
import com.moneydance.modules.features.moneylens.tools.GetCurrenciesTool
import com.moneydance.modules.features.moneylens.tools.GetInvestmentIncomeTool
import com.moneydance.modules.features.moneylens.tools.GetInvestmentsTool
import com.moneydance.modules.features.moneylens.tools.GetNetWorthHistoryTool
import com.moneydance.modules.features.moneylens.tools.GetNetWorthTool
import com.moneydance.modules.features.moneylens.tools.GetRemindersTool
import com.moneydance.modules.features.moneylens.tools.GetSecurityPerformanceTool
import com.moneydance.modules.features.moneylens.tools.GetSecurityPricesTool
import com.moneydance.modules.features.moneylens.tools.GetSpendingTrendsTool
import com.moneydance.modules.features.moneylens.tools.GetTransactionsTool
import com.moneydance.modules.features.moneylens.tools.HelloTool
import com.moneydance.modules.features.moneylens.tools.ListAccountsTool
import com.moneydance.modules.features.moneylens.tools.ListCategoriesTool
import com.moneydance.modules.features.moneylens.tools.ListTagsTool
import com.moneydance.modules.features.moneylens.tools.PingTool
import com.moneydance.modules.features.moneylens.tools.UpdateSecurityPricesTool
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper
import io.modelcontextprotocol.json.schema.jackson2.DefaultJsonSchemaValidator
import io.modelcontextprotocol.server.McpSyncServer
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider
import io.modelcontextprotocol.spec.McpSchema
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import org.eclipse.jetty.ee10.servlet.ServletContextHandler
import org.eclipse.jetty.ee10.servlet.ServletHolder
import org.eclipse.jetty.server.Server
import org.eclipse.jetty.server.ServerConnector
import java.io.PrintWriter
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds
import io.modelcontextprotocol.server.McpServer as McpServerFactory

class McpServer(
    private val accountRepository: AccountRepository,
    val port: Int = 51234,
) {
    private val lifecycleLock = Any()
    private var jettyServer: Server? = null
    private var mcpSyncServer: McpSyncServer? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    val endpointUrl: String
        get() = "http://127.0.0.1:$port/mcp"

    fun start() {
        synchronized(lifecycleLock) {
            if (isRunning) return

            val dateModule =
                SimpleModule().apply {
                    addSerializer(LocalDate::class.java, LocalDateSerializer())
                    addDeserializer(LocalDate::class.java, LocalDateDeserializer())
                }

            val jsonObjectMapper =
                ObjectMapper()
                    .registerKotlinModule()
                    .registerModule(dateModule)
                    .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)

            val transportProvider =
                HttpServletStreamableServerTransportProvider
                    .builder()
                    .jsonMapper(JacksonMcpJsonMapper(jsonObjectMapper))
                    .mcpEndpoint("/mcp")
                    .build()

            val pingTool = PingTool(accountRepository, jsonObjectMapper, SERVER_VERSION).spec
            val listAccountsTool = ListAccountsTool(accountRepository, jsonObjectMapper).spec
            val listCategoriesTool = ListCategoriesTool(accountRepository, jsonObjectMapper).spec
            val getTransactionsTool = GetTransactionsTool(accountRepository, jsonObjectMapper).spec
            val createTransactionsTool = CreateTransactionsTool(accountRepository, jsonObjectMapper).spec
            val getNetWorthTool = GetNetWorthTool(accountRepository, jsonObjectMapper).spec
            val getNetWorthHistoryTool = GetNetWorthHistoryTool(accountRepository, jsonObjectMapper).spec
            val getCurrenciesTool = GetCurrenciesTool(accountRepository, jsonObjectMapper).spec
            val getInvestmentsTool = GetInvestmentsTool(accountRepository, jsonObjectMapper).spec
            val getInvestmentIncomeTool = GetInvestmentIncomeTool(accountRepository, jsonObjectMapper).spec
            val getSecurityPricesTool = GetSecurityPricesTool(accountRepository, jsonObjectMapper).spec
            val updateSecurityPricesTool = UpdateSecurityPricesTool(accountRepository, jsonObjectMapper).spec
            val getSecurityPerformanceTool = GetSecurityPerformanceTool(accountRepository, jsonObjectMapper).spec
            val listTagsTool = ListTagsTool(accountRepository, jsonObjectMapper).spec
            val getSpendingTrendsTool = GetSpendingTrendsTool(accountRepository, jsonObjectMapper).spec
            val getRemindersTool = GetRemindersTool(accountRepository, jsonObjectMapper).spec
            val resources = MoneydanceResources(accountRepository, jsonObjectMapper).specifications

            var createdMcpServer: McpSyncServer? = null
            var createdJettyServer: Server? = null
            try {
                createdMcpServer =
                    McpServerFactory
                        .sync(transportProvider)
                        .serverInfo("moneylens", SERVER_VERSION)
                        .capabilities(
                            McpSchema.ServerCapabilities
                                .builder()
                                .tools(true)
                                .resources(false, false)
                                .build(),
                        ).jsonMapper(JacksonMcpJsonMapper(jsonObjectMapper))
                        .jsonSchemaValidator(DefaultJsonSchemaValidator(jsonObjectMapper))
                        .tools(
                            HelloTool.specification,
                            pingTool,
                            listAccountsTool,
                            listCategoriesTool,
                            listTagsTool,
                            getTransactionsTool,
                            createTransactionsTool,
                            getSpendingTrendsTool,
                            getRemindersTool,
                            getNetWorthTool,
                            getNetWorthHistoryTool,
                            getCurrenciesTool,
                            getInvestmentsTool,
                            getInvestmentIncomeTool,
                            getSecurityPricesTool,
                            updateSecurityPricesTool,
                            getSecurityPerformanceTool,
                        ).resources(resources)
                        .build()

                val flushingServlet = PreambleFlushingMcpServlet(transportProvider)
                createdJettyServer =
                    Server().apply {
                        stopTimeout = 3.seconds.inWholeMilliseconds
                        addConnector(
                            ServerConnector(this).apply {
                                host = "127.0.0.1"
                                port = this@McpServer.port
                            },
                        )
                        handler =
                            ServletContextHandler().apply {
                                addServlet(
                                    ServletHolder(flushingServlet).apply {
                                        isAsyncSupported = true
                                    },
                                    "/*",
                                )
                            }
                        start()
                    }

                mcpSyncServer = createdMcpServer
                jettyServer = createdJettyServer
                isRunning = true
                System.err.println("MCP server started on $endpointUrl")
            } catch (e: Exception) {
                runCatching { createdMcpServer?.close() }
                runCatching { createdJettyServer?.stop() }
                runCatching { createdJettyServer?.destroy() }
                mcpSyncServer = null
                jettyServer = null
                isRunning = false
                throw e
            }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            if (!isRunning && jettyServer == null && mcpSyncServer == null) return
            runCatching { mcpSyncServer?.close() }
            runCatching { jettyServer?.stop() }
            runCatching { jettyServer?.join() }
            runCatching { jettyServer?.destroy() }
            mcpSyncServer = null
            jettyServer = null
            isRunning = false
            System.err.println("MCP server stopped ($endpointUrl)")
        }
    }

    companion object {
        const val SERVER_VERSION = "0.5.0"
    }
}

class PreambleFlushingMcpServlet(
    private val delegate: HttpServlet,
) : HttpServlet() {
    override fun init(config: jakarta.servlet.ServletConfig) {
        super.init(config)
        delegate.init(config)
    }

    override fun service(
        req: HttpServletRequest,
        res: HttpServletResponse,
    ) {
        val method = req.method
        val wrappedRes =
            object : HttpServletResponseWrapper(res) {
                private var writer: PrintWriter? = null

                override fun getWriter(): PrintWriter {
                    writer?.let { return it }

                    val originalWriter = super.getWriter()
                    // Write SSE preamble for GET request to flush headers
                    if (method == "GET" && (res.contentType ?: "").contains("text/event-stream")) {
                        originalWriter.write(":\n\n")
                        originalWriter.flush()
                    }
                    writer = originalWriter
                    return originalWriter
                }
            }
        delegate.service(req, wrappedRes)
    }
}
