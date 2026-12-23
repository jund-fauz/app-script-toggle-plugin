package com.jundfauz.appscriptenvironment.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.util.xmlb.annotations.XCollection

/** How the TypeScript compiler checks Apps Script files. */
enum class TypeCheckMode(private val label: String) {
    OFF("Off"),
    STANDARD("On"),
    STRICT("Strict (every parameter needs a type, null and undefined are checked)");

    override fun toString(): String = label
}

@Service(Service.Level.APP)
@State(
    name = "AppsScriptEnvironmentSettings",
    storages = [Storage("appsScriptEnvironment.xml")]
)
class AppsScriptSettingsState : PersistentStateComponent<AppsScriptSettingsState.State> {

    data class State(
        var baseTypesLibraryName: String = DEFAULT_BASE_TYPES_LIBRARY,
        var applyTwoSpaceIndent: Boolean = true,
        var typeCheckMode: TypeCheckMode = TypeCheckMode.STANDARD,
        @XCollection(propertyElementName = "libraries")
        var libraries: MutableList<AppsScriptLibraryConfig> = mutableListOf()
    )

    private var myState: State = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    var baseTypesLibraryName: String
        get() = myState.baseTypesLibraryName.ifBlank { DEFAULT_BASE_TYPES_LIBRARY }
        set(value) {
            myState.baseTypesLibraryName = value.trim().ifBlank { DEFAULT_BASE_TYPES_LIBRARY }
        }

    var applyTwoSpaceIndent: Boolean
        get() = myState.applyTwoSpaceIndent
        set(value) {
            myState.applyTwoSpaceIndent = value
        }

    var typeCheckMode: TypeCheckMode
        get() = myState.typeCheckMode
        set(value) {
            myState.typeCheckMode = value
        }

    val libraries: MutableList<AppsScriptLibraryConfig>
        get() = myState.libraries

    fun findLibrary(name: String): AppsScriptLibraryConfig? =
        myState.libraries.firstOrNull { it.name.equals(name, ignoreCase = false) }

    fun upsertLibrary(config: AppsScriptLibraryConfig, previousName: String? = null) {
        val lookupName = previousName ?: config.name
        val index = myState.libraries.indexOfFirst { it.name == lookupName }
        val copy = config.deepCopy()
        if (index >= 0) {
            myState.libraries[index] = copy
        } else {
            myState.libraries.add(copy)
        }
    }

    fun removeLibrary(name: String): Boolean =
        myState.libraries.removeIf { it.name == name }

    companion object {
        const val DEFAULT_BASE_TYPES_LIBRARY = "@types/google-apps-script"

        @JvmStatic
        fun getInstance(): AppsScriptSettingsState =
            ApplicationManager.getApplication().getService(AppsScriptSettingsState::class.java)
    }
}
