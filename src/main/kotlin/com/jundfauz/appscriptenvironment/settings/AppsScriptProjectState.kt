package com.jundfauz.appscriptenvironment.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.project.Project
import com.intellij.util.xmlb.annotations.XCollection

@Service(Service.Level.PROJECT)
@State(
    name = "AppsScriptEnvironmentProjectState",
    storages = [Storage(StoragePathMacros.WORKSPACE_FILE)]
)
class AppsScriptProjectState : PersistentStateComponent<AppsScriptProjectState.State> {

    data class State(
        var hasIndentBackup: Boolean = false,
        var wasUsingPerProjectSettings: Boolean = false,
        var hadMainProjectCodeStyle: Boolean = false,
        var originalIndentSize: Int = 4,
        var originalTabSize: Int = 4,
        var originalContinuationIndentSize: Int = 4,
        var originalUseTabCharacter: Boolean = false,
        var originalAutodetectIndents: Boolean = true,
        @XCollection(propertyElementName = "libraryPins")
        var libraryPins: MutableList<LibraryPin> = mutableListOf()
    )

    private var myState: State = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    companion object {
        @JvmStatic
        fun getInstance(project: Project): AppsScriptProjectState =
            project.getService(AppsScriptProjectState::class.java)
    }
}
