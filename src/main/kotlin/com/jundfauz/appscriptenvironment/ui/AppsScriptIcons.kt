package com.jundfauz.appscriptenvironment.ui

import com.intellij.openapi.util.IconLoader
import javax.swing.Icon

object AppsScriptIcons {
    @JvmField
    val Enabled: Icon = IconLoader.getIcon("/icons/appsScriptOn.svg", AppsScriptIcons::class.java)

    @JvmField
    val Disabled: Icon = IconLoader.getIcon("/icons/appsScriptOff.svg", AppsScriptIcons::class.java)
}
