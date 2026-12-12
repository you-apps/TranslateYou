/*
 * Copyright (c) 2023 You Apps
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.bnyro.translate.ui.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Badge
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bnyro.translate.App
import com.bnyro.translate.R
import com.bnyro.translate.ext.capitalize
import com.bnyro.translate.ext.toastFromMainThread
import com.bnyro.translate.obj.ListPreferenceOption
import com.bnyro.translate.ui.components.prefs.DropDownSelectPreference
import com.bnyro.translate.ui.components.prefs.EditTextPreference
import com.bnyro.translate.ui.components.prefs.ListPreferenceDialog
import com.bnyro.translate.ui.components.prefs.PreferenceItem
import com.bnyro.translate.util.Preferences
import net.youapps.translation_engines.ApiKeyState

@Composable
fun EnginePref() {
    val engines = App.translationEngines

    var selectedName by remember {
        mutableStateOf(
            Preferences.get(
                Preferences.selectedEngineKey,
                App.translationEngines.first().name
            )
        )
    }
    val selectedEngineIndex = engines.indexOfFirst { it.name == selectedName }
    val selectedEngine = engines[selectedEngineIndex]

    DropDownSelectPreference(
        preferenceKey = Preferences.selectedEngineKey,
        preview = { currentSelectedEngine ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.translate_with))
                Spacer(modifier = Modifier.width(5.dp))
                Badge {
                    Text(
                        modifier = Modifier.padding(3.dp),
                        text = currentSelectedEngine,
                        fontSize = 16.sp
                    )
                }
            }
        },
        items = engines.map { it.name },
        onSelect = { engineName ->
            selectedName = engineName

            selectedEngine.createOrRecreate()
        }
    )

    val context = LocalContext.current
    for (engine in engines) {
        var engineModified = remember { false }
        var instanceUrl by remember {
            mutableStateOf(engine.getUrl())
        }

        var apiKey by remember {
            mutableStateOf(engine.getApiKey())
        }

        DisposableEffect(Unit) {
            onDispose {
                // when the screen is closed, automatically refresh the engine if it was modified
                if (engineModified) {
                    try {
                        // append "/" suffix to base URL, otherwise Retrofit crashes when
                        // having base urls with paths, e.g. example.com/translate
                        if (!instanceUrl.endsWith("/")) {
                            Preferences.put(Preferences.apiUrlPrefKey(engine), "$instanceUrl/")
                        }

                        engine.createOrRecreate()
                    } catch (e: Exception) {
                        context.toastFromMainThread(e.localizedMessage.orEmpty())
                    }

                    engineModified = false
                }
            }
        }

        if (selectedEngine == engine) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(5.dp))

                if (engine.urlModifiable) {
                    EditTextPreference(
                        preferenceKey = Preferences.apiUrlPrefKey(engine),
                        value = instanceUrl,
                        labelText = stringResource(R.string.instance)
                    ) {
                        instanceUrl = it
                        engineModified = true
                    }
                }

                if (engine.apiKeyState != ApiKeyState.DISABLED) {
                    EditTextPreference(
                        preferenceKey = Preferences.apiKeyPrefKey(engine),
                        value = apiKey.orEmpty(),
                        labelText = stringResource(id = R.string.api_key) + when (engine.apiKeyState) {
                            ApiKeyState.REQUIRED -> " (${stringResource(R.string.required)})"
                            ApiKeyState.OPTIONAL -> " (${stringResource(R.string.optional)})"
                            else -> ""
                        }
                    ) {
                        apiKey = it
                        engineModified = true
                    }
                }

                when {
                    engine.supportedModels.isNotEmpty() -> {
                        var showEngineSelDialog by remember {
                            mutableStateOf(false)
                        }

                        Spacer(
                            modifier = Modifier
                                .height(10.dp)
                        )

                        PreferenceItem(
                            title = stringResource(R.string.translation_api),
                            summary = stringResource(R.string.st_selected_engine)
                        ) {
                            showEngineSelDialog = true
                        }

                        if (showEngineSelDialog) {
                            var selectedAvailableEngine by remember {
                                mutableStateOf(
                                    Preferences.get(
                                        Preferences.selectedModelPrefKey(engine),
                                        engine.supportedModels.first()
                                    )
                                )
                            }

                            ListPreferenceDialog(
                                preferenceKey = null,
                                onDismissRequest = { showEngineSelDialog = false },
                                options = engine.supportedModels.mapIndexed { index, it ->
                                    ListPreferenceOption(
                                        it.replace("_", " ").capitalize(),
                                        value = index,
                                    )
                                },
                                currentValue = engine.supportedModels.indexOf(
                                    selectedAvailableEngine
                                )
                                    .takeIf { it >= 0 }
                            ) { selectedModel ->
                                val selectedModel = engine.supportedModels[selectedModel.value]
                                Preferences.put(
                                    Preferences.selectedModelPrefKey(engine),
                                    selectedModel
                                )
                                selectedAvailableEngine = selectedModel

                                engineModified = true
                            }
                        }
                    }
                }
            }
        }
    }
}
