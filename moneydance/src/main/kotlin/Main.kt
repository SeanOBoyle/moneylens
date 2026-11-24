package com.moneydance.modules.features.moneylens

import com.moneydance.apps.md.controller.FeatureModule
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Frame
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.KeyEvent
import java.io.File
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.SwingWorker

private const val URI = "moneylens:control"

/**
 * Money Lens extension entry point.
 *
 * The MCP server defaults to stopped whenever Moneydance launches; users start or stop it
 * explicitly via Extensions -> Money Lens.
 */
@Suppress("unused")
class Main : FeatureModule() {
    private val mcpServer =
        McpServer(
            MoneydanceAccountRepository(
                accountBookSupplier = { context?.currentAccountBook },
                moneydanceVersionSupplier = { context?.version },
                moneydanceBuildSupplier = { context?.build?.toString() ?: "unknown" },
            ),
        )

    private var controlDialog: McpControlDialog? = null

    /**
     * Called by Moneydance when the extension is loaded. Registers the Extensions menu item
     * without auto-starting the MCP server.
     */
    override fun init() {
        try {
            ensureStateDirectory()
            context!!.registerFeature(this, URI, null, "Money Lens")
        } catch (e: Exception) {
            e.printStackTrace(System.err)
        }
    }

    override fun handleEvent(appEvent: String) {
        if (appEvent == "md:file:closing" || appEvent == "md:app:exiting") {
            stopServerAndRefreshUi()
        }
    }

    private fun stopServerAndRefreshUi() {
        runCatching { mcpServer.stop() }
        SwingUtilities.invokeLater {
            controlDialog?.refreshState()
        }
    }

    private fun cleanupInternal() {
        runCatching { mcpServer.stop() }
        SwingUtilities.invokeLater {
            controlDialog?.dispose()
            controlDialog = null
        }
    }

    override fun unload() = cleanupInternal()

    override fun cleanup() = cleanupInternal()

    /**
     * Called by Moneydance when the user selects Extensions -> Money Lens.
     */
    override fun invoke(uri: String) {
        if (uri != URI) return
        SwingUtilities.invokeLater {
            val existing = controlDialog
            if (existing != null && existing.isDisplayable) {
                existing.refreshState()
                existing.isVisible = true
                existing.toFront()
                existing.requestFocus()
            } else {
                val owner = Frame.getFrames().firstOrNull { it.isShowing && it.isActive }
                    ?: Frame.getFrames().firstOrNull { it.isShowing }
                val dialog = McpControlDialog(owner, mcpServer)
                controlDialog = dialog
                dialog.isVisible = true
            }
        }
    }

    /**
     * Returns the name of the extension.
     */
    override fun getName(): String = "Money Lens"

    private fun ensureStateDirectory() {
        val stateDir = getStateDirectory()
        if (!stateDir.exists()) {
            stateDir.mkdirs()
        }
    }

    private fun getStateDirectory(): File {
        val userHome = System.getProperty("user.home")
        val osName = System.getProperty("os.name")

        return when {
            osName.startsWith("windows", ignoreCase = true) -> {
                // Windows: %APPDATA%\MoneyLens
                val appData = System.getenv("APPDATA") ?: "$userHome\\AppData\\Roaming"
                File(appData, "MoneyLens")
            }

            osName.startsWith("mac", ignoreCase = true) -> {
                // macOS: ~/Library/Application Support/MoneyLens
                File(userHome, "Library/Application Support/MoneyLens")
            }

            else -> {
                // Unix: ~/.config/moneylens
                val configHome = System.getenv("XDG_CONFIG_HOME") ?: "$userHome/.config"
                File(configHome, "moneylens")
            }
        }
    }
}

internal class McpControlDialog(
    owner: Frame?,
    private val mcpServer: McpServer,
) : JDialog(owner, "Money Lens MCP Server", false) {
    private val statusLabel = JLabel()
    private val endpointLabel = JLabel(mcpServer.endpointUrl)
    private val errorLabel = JLabel()
    private val toggleButton = JButton()
    private val closeButton = JButton("Close")
    private var isTransitioning = false

    init {
        defaultCloseOperation = HIDE_ON_CLOSE
        isResizable = false

        val content = JPanel(BorderLayout(0, 12))
        content.border = BorderFactory.createEmptyBorder(16, 18, 14, 18)

        val infoPanel = JPanel(GridBagLayout())
        val gbc =
            GridBagConstraints().apply {
                anchor = GridBagConstraints.WEST
                insets = Insets(3, 0, 3, 12)
            }

        statusLabel.font = statusLabel.font.deriveFont(Font.BOLD, statusLabel.font.size2D + 1f)

        gbc.gridx = 0
        gbc.gridy = 0
        infoPanel.add(JLabel("Status:"), gbc)
        gbc.gridx = 1
        gbc.insets = Insets(3, 0, 3, 0)
        infoPanel.add(statusLabel, gbc)

        gbc.gridx = 0
        gbc.gridy = 1
        gbc.insets = Insets(3, 0, 3, 12)
        infoPanel.add(JLabel("Endpoint:"), gbc)
        gbc.gridx = 1
        gbc.insets = Insets(3, 0, 3, 0)
        infoPanel.add(endpointLabel, gbc)

        gbc.gridx = 0
        gbc.gridy = 2
        gbc.insets = Insets(3, 0, 3, 12)
        infoPanel.add(JLabel("Version:"), gbc)
        gbc.gridx = 1
        gbc.insets = Insets(3, 0, 3, 0)
        infoPanel.add(JLabel("v${McpServer.SERVER_VERSION}"), gbc)

        val hintLabel = JLabel("Defaults to stopped each time Moneydance launches.")
        hintLabel.font = hintLabel.font.deriveFont(hintLabel.font.size2D - 1f)
        hintLabel.foreground = Color(0x66, 0x66, 0x66)
        gbc.gridx = 0
        gbc.gridy = 3
        gbc.gridwidth = 2
        gbc.insets = Insets(10, 0, 0, 0)
        infoPanel.add(hintLabel, gbc)

        errorLabel.foreground = Color(0xB0, 0x2A, 0x2A)
        errorLabel.isVisible = false
        gbc.gridx = 0
        gbc.gridy = 4
        gbc.gridwidth = 2
        gbc.insets = Insets(6, 0, 0, 0)
        infoPanel.add(errorLabel, gbc)

        content.add(infoPanel, BorderLayout.CENTER)

        val buttonPanel = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
        toggleButton.addActionListener { toggleServer() }
        closeButton.addActionListener { isVisible = false }
        buttonPanel.add(toggleButton)
        buttonPanel.add(closeButton)
        content.add(buttonPanel, BorderLayout.SOUTH)

        rootPane.defaultButton = toggleButton
        rootPane.registerKeyboardAction(
            { isVisible = false },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )

        contentPane = content
        refreshState()
        minimumSize = Dimension(380, 175)
        pack()
        setLocationRelativeTo(owner)
    }

    fun refreshState(errorMessage: String? = null) {
        val running = mcpServer.isRunning
        if (running) {
            statusLabel.text = "● Running"
            statusLabel.foreground = Color(0x1B, 0x7F, 0x3A)
            toggleButton.text = "Stop MCP Server"
        } else {
            statusLabel.text = "● Stopped"
            statusLabel.foreground = Color(0xA3, 0x3A, 0x3A)
            toggleButton.text = "Start MCP Server"
        }
        toggleButton.isEnabled = !isTransitioning

        if (!errorMessage.isNullOrBlank()) {
            val escaped =
                errorMessage
                    .replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
            errorLabel.text = "<html><body style='width:320px'>Error: $escaped</body></html>"
            errorLabel.isVisible = true
        } else {
            errorLabel.text = ""
            errorLabel.isVisible = false
        }
        pack()
    }

    private fun toggleServer() {
        if (isTransitioning) return
        val shouldStart = !mcpServer.isRunning
        isTransitioning = true
        toggleButton.isEnabled = false
        toggleButton.text = if (shouldStart) "Starting..." else "Stopping..."
        errorLabel.isVisible = false

        object : SwingWorker<Unit, Unit>() {
            override fun doInBackground() {
                if (shouldStart) {
                    mcpServer.start()
                } else {
                    mcpServer.stop()
                }
            }

            override fun done() {
                isTransitioning = false
                try {
                    get()
                    refreshState()
                } catch (e: Exception) {
                    val cause = e.cause ?: e
                    cause.printStackTrace(System.err)
                    refreshState(cause.message ?: cause.javaClass.simpleName)
                }
            }
        }.execute()
    }
}
