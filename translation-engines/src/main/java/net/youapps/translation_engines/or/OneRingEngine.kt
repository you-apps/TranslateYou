/*
 * Copyright (c) 2024 You Apps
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

package net.youapps.translation_engines.or

import java.util.*
import net.youapps.translation_engines.ApiKeyState
import net.youapps.translation_engines.EngineSettingsProvider
import net.youapps.translation_engines.Language
import net.youapps.translation_engines.RetrofitHelper
import net.youapps.translation_engines.Translation
import net.youapps.translation_engines.TranslationEngine

class OneRingEngine(settingsProvider: EngineSettingsProvider) :
    TranslationEngine(settingsProvider) {
    override val name = "OneRing"
    override val apiKeyState = ApiKeyState.OPTIONAL
    override val urlModifiable = true
    override val defaultUrl = "https://your.instance.domain"
    override val supportedModels = listOf(
        "google_translate",
        "deepl",
        "deepl_translate",
        "fb_mbart50",
        "koboldapi_translate",
        "openai_chat",
        "t5_mt",
        "multi_sources",
        "gemini_chat",
        "bloomz",
        "opus_mt",
        "lingvanex",
        "no_translate",
        "fb_nllb_translate",
        "libre_translate",
        "use_mid_lang",
        "no_translate2",
        "vsegpt_chat",
        "fb_nllb_ctranslate2"
    )

    private lateinit var api: OneRing

    override fun createOrRecreate(): TranslationEngine = apply {
        api = RetrofitHelper.createApi(this)
    }

    override suspend fun getLanguages(): List<Language> {
        return Locale.getAvailableLocales().map {
            Language(it.language, it.getDisplayName(Locale.getDefault()))
        }
            .distinctBy { it.code }
    }

    override suspend fun translate(query: String, source: String?, target: String): Translation {
        val response = api.translate(
            text = query,
            from = source ?: "",
            to = target,
            apiKey = getApiKey(),
            plugin = getSelectedModel() ?: throw IllegalArgumentException("No model selected")
        )

        return Translation(response.result)
    }
}