package com.ganguydhrubo.aira.mcp.ui

import com.ganguydhrubo.aira.core.cap.mcp.McpCatalog
import com.ganguydhrubo.aira.core.cap.mcp.McpPreset
import com.ganguydhrubo.aira.settings.McpServerConfig
import com.ganguydhrubo.aira.settings.McpServerStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The connection stage of guided onboarding. The state machine of directory browsing and connection orchestration; the UI reads only this state and does not assemble URL/header/argv itself. */
sealed interface McpConnectStage {
    /** Browsing the directory (or no preset opened). */
    data object Browsing : McpConnectStage

    /** A preset is open: fill fields / authorise / confirm the stdio package / wait for the connection. */
    data class Form(
        val preset: McpPreset,
        val values: Map<String, String>,
        val secretValues: Map<String, String>,
        val connecting: Boolean,
        val needsPackageConsent: Boolean,
        val error: String?,
    ) : McpConnectStage

    /** Connected and enabled; tools come from the real tool catalogue. */
    data class Connected(val config: McpServerConfig, val tools: List<String>) : McpConnectStage
}

/**
 * Orchestrate a directory preset into the existing connection path of [McpServerStore]: fill fields -> (authorise/confirm the package when needed) -> connect and read the tools.
 * Secrets go only through the store's encrypted storage and do not enter any log or ordinary config outside this state.
 */
class McpConnectorState(
    private val store: McpServerStore,
    private val catalog: McpCatalog,
    private val scope: CoroutineScope,
) {
    private val _stage = MutableStateFlow<McpConnectStage>(McpConnectStage.Browsing)
    val stage: StateFlow<McpConnectStage> = _stage.asStateFlow()

    /** The connection/authorisation job in progress; tests wait for it to settle with join, and the UI aborts it with [cancel]. */
    internal var inFlight: Job? = null
        private set

    /** Open a preset and present only the fields that preset declares; a stdio one with a package that is not yet confirmed goes into pending confirmation. Reopening the same preset keeps the uncommitted non-secret draft and discards the secret draft. */
    fun openPreset(id: String) {
        cancel()
        val preset = catalog.presets.find { it.id == id } ?: return
        val needsConsent = preset.packageSpec?.let { !store.packageAccepted(it) } == true
        val existing = _stage.value as? McpConnectStage.Form
        _stage.value = if (existing?.preset?.id == id) {
            existing.copy(connecting = false, error = null, needsPackageConsent = needsConsent, secretValues = emptyMap())
        } else {
            McpConnectStage.Form(
                preset = preset,
                values = emptyMap(),
                secretValues = emptyMap(),
                connecting = false,
                needsPackageConsent = needsConsent,
                error = null,
            )
        }
    }

    /** Update a field: secret fields and ordinary fields are stored apart, and a secret never enters the ordinary config. */
    fun updateField(id: String, value: String) {
        val form = _stage.value as? McpConnectStage.Form ?: return
        val isSecret = form.preset.fields.any { it.id == id && it.secret }
        _stage.value = if (isSecret) {
            form.copy(secretValues = form.secretValues + (id to value))
        } else {
            form.copy(values = form.values + (id to value))
        }
    }

    /** Confirm the stdio package (name + exact version + source) and then continue connecting. */
    fun confirmPackage() {
        val form = _stage.value as? McpConnectStage.Form ?: return
        form.preset.packageSpec?.let { store.acceptPackage(it) }
        connect()
    }

    /** The connection entry for no auth / API Key / stdio (package confirmed). OAuth uses [authorize]. */
    fun connect() {
        val form = _stage.value as? McpConnectStage.Form ?: return
        val preset = form.preset
        val spec = preset.packageSpec
        if (spec != null && !store.packageAccepted(spec)) {
            _stage.value = form.copy(needsPackageConsent = true, error = null)
            return
        }
        launch(form) {
            store.connectPreset(preset.id, form.values, form.secretValues).fold(
                onSuccess = { result ->
                    store.presetConfig(preset.id, form.values).fold(
                        onSuccess = { config -> McpConnectStage.Connected(config, result.tools) },
                        onFailure = { form.copy(connecting = false, error = it.message) },
                    )
                },
                onFailure = { form.copy(connecting = false, error = it.message) },
            )
        }
    }

    /** OAuth: after saving the config follow the existing discovery/registration/PKCE flow; once the callback gets the token the tool catalogue is read automatically. Retry/re-authorise reuses the same config id and creates no duplicate entry. */
    fun authorize(openBrowser: (String) -> Unit) {
        val form = _stage.value as? McpConnectStage.Form ?: return
        val preset = form.preset
        launch(form) {
            val config = store.presetConfig(preset.id, form.values).getOrElse {
                return@launch form.copy(connecting = false, error = it.message)
            }
            val saved = store.savePreset(config).getOrElse {
                return@launch form.copy(connecting = false, error = it.message)
            }
            store.authorize(saved, openBrowser).getOrElse {
                store.setEnabled(saved.id, false)
                return@launch form.copy(connecting = false, error = it.message)
            }
            store.test(saved).fold(
                onSuccess = { McpConnectStage.Connected(saved, it.tools) },
                onFailure = {
                    store.setEnabled(saved.id, false)
                    form.copy(connecting = false, error = it.message)
                },
            )
        }
    }

    /** Retry after a failure: follows the original preset's current fields and confirmed state. */
    fun retry() = connect()

    /**
     * Replace only the secrets of the non-empty fields in [secrets]; an empty value keeps the original secret. Written only to encrypted storage, never to ordinary config.
     * Fields not declared in the preset snapshot are ignored, to prevent writing an arbitrary key as a secret.
     */
    fun replaceSecrets(config: McpServerConfig, secrets: Map<String, String>) {
        val declared = config.presetSnapshot?.fields?.filter { it.secret }?.map { it.id }?.toSet()
        secrets.forEach { (fieldId, value) ->
            if (value.isNotBlank() && (declared == null || fieldId in declared)) {
                store.setSecret(config.id, fieldId, value)
            }
        }
    }

    /** Cancel the connection/download in progress; the draft (non-secret input) is kept in the Form. */
    fun cancel() {
        inFlight?.cancel()
        inFlight = null
        val form = _stage.value as? McpConnectStage.Form ?: return
        if (form.connecting) _stage.value = form.copy(connecting = false)
    }

    /** Back to directory browsing. */
    fun close() {
        cancel()
        _stage.value = McpConnectStage.Browsing
    }

    private fun launch(form: McpConnectStage.Form, block: suspend () -> McpConnectStage) {
        inFlight = scope.launch {
            _stage.value = form.copy(connecting = true, error = null)
            val result = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A pre-check error such as a missing required field is also shown as a failed state, and does not bubble up and crash.
                form.copy(connecting = false, error = e.message ?: e.javaClass.simpleName)
            }
            _stage.value = if (result is McpConnectStage.Form) {
                // The fields can still be edited during connecting; when it settles, bring back the current draft (non-secret values + secret values + package confirmation state), and do not overwrite the edits with the old snapshot from the moment of the click.
                val current = _stage.value as? McpConnectStage.Form
                result.copy(
                    values = current?.values ?: result.values,
                    secretValues = current?.secretValues ?: result.secretValues,
                    needsPackageConsent = current?.needsPackageConsent ?: result.needsPackageConsent,
                )
            } else {
                result
            }
        }
    }
}
