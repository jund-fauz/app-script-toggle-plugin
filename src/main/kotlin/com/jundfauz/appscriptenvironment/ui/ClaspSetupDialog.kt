package com.jundfauz.appscriptenvironment.ui

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.panel
import com.jundfauz.appscriptenvironment.versions.AppsScriptLibrarySnapshots
import com.jundfauz.appscriptenvironment.versions.AppsScriptLibraryVersionService
import com.jundfauz.appscriptenvironment.versions.ClaspException
import java.awt.datatransfer.StringSelection
import javax.swing.Action
import javax.swing.JComponent

/** Explains how to install clasp and log in to it, and checks the result. */
class ClaspSetupDialog(private val project: Project) : DialogWrapper(project, true) {

    private val statusLabel = JBLabel()

    init {
        title = "Set Up clasp"
        setOKButtonText("Close")
        init()
        check()
    }

    override fun createActions(): Array<Action> = arrayOf(okAction)

    override fun createCenterPanel(): JComponent = panel {
        row {
            text(
                "The plugin uses clasp, Google's Apps Script command line tool, to list the versions of a library " +
                    "and download the one your project uses.",
                maxLineLength = 70
            )
        }
        row("Status:") {
            cell(statusLabel)
            button("Check Again") { check() }
        }
        separator()
        row("1.") {
            text("Install Node.js 20 or newer, if you do not have it.")
            link("nodejs.org") { BrowserUtil.browse("https://nodejs.org/en/download") }
        }
        row("2.") { text("Install or update clasp in a terminal:") }
        commandRow("npm install -g @google/clasp")
        row("3.") {
            text("Turn on the Google Apps Script API for your account.")
            link("Open Apps Script settings") { BrowserUtil.browse("https://script.google.com/home/usersettings") }
        }
        row("4.") { text("Log in with an account that can open the library:") }
        commandRow("clasp login")
        row { comment("If clasp is still not found after installing it, restart WebStorm.") }
    }

    private fun Panel.commandRow(command: String) {
        indent {
            row {
                textField().applyToComponent {
                    text = command
                    isEditable = false
                    columns = 28
                }
                button("Copy") { CopyPasteManager.getInstance().setContents(StringSelection(command)) }
            }
        }
    }

    private fun check() {
        showStatus("Checking...", JBColor.GRAY)
        ApplicationManager.getApplication().executeOnPooledThread {
            val failure = try {
                AppsScriptLibrarySnapshots.clasp.checkSetup()
                null
            } catch (e: ClaspException) {
                e
            }
            ApplicationManager.getApplication().invokeLater({
                if (failure == null) {
                    showStatus("clasp is installed and logged in", JBColor(0x2E7D32, 0x66BB6A))
                    if (!project.isDisposed) AppsScriptLibraryVersionService.getInstance(project).refreshAsync()
                } else {
                    showStatus(failure.message.orEmpty(), JBColor(0xC62828, 0xEF5350))
                }
            }, ModalityState.any())
        }
    }

    private fun showStatus(text: String, color: JBColor) {
        statusLabel.text = text
        statusLabel.foreground = color
    }
}
