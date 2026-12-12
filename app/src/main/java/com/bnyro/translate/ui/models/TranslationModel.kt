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

package com.bnyro.translate.ui.models

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bnyro.translate.App
import com.bnyro.translate.DatabaseHolder.Companion.Db
import com.bnyro.translate.R
import com.bnyro.translate.db.obj.DbLanguage
import com.bnyro.translate.db.obj.HistoryItem
import com.bnyro.translate.db.obj.HistoryItemType
import com.bnyro.translate.ext.toastFromMainThread
import com.bnyro.translate.util.JsonHelper
import com.bnyro.translate.util.Preferences
import com.bnyro.translate.util.TessHelper
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.youapps.translation_engines.Language
import net.youapps.translation_engines.Translation
import net.youapps.translation_engines.TranslationEngine

class TranslationModel : ViewModel() {
    var engine by mutableStateOf(getCurrentEngine())

    var simTranslationEnabled by mutableStateOf(
        Preferences.get(Preferences.simultaneousTranslationKey, false)
    )
    var enabledSimEngines = getEnabledEngines()

    var availableLanguages: List<Language> by mutableStateOf(emptyList())

    var sourceLanguage by mutableStateOf(
        getLanguageByPrefKey(Preferences.sourceLanguage) ?: Language("", "Auto")
    )

    var targetLanguage by mutableStateOf(
        getLanguageByPrefKey(Preferences.targetLanguage) ?: Language("en", "English")
    )

    var insertedText by mutableStateOf("")

    var translation by mutableStateOf(Translation(""))

    var translatedTexts by mutableStateOf(
        App.translationEngines
            .associate { it.name to Translation("") }
    )

    var bookmarkedLanguages by mutableStateOf(listOf<Language>())

    var translating by mutableStateOf(false)
    var languagesLoadInProgress by mutableStateOf(false)

    // make sure to not display error messages multiple times by setting replay to 0
    private val _apiError = MutableSharedFlow<Exception?>(replay = 0)
    val apiError = _apiError.asSharedFlow()

    private var simTranslationJobs = emptyList<Job>()

    private var mediaPlayer: MediaPlayer? = null
    private var audioFile: File? = null

    var annotatedBitmap: AnnotatedBitmap? by mutableStateOf(null)
    var annotatedBitmapTranslationsLoading by mutableStateOf(false)

    // used to auto-focus the translation input field on initial app startup
    var alreadyAutoFocusedInputField = false

    /**
     * A cache of audio data that contains at most [MAX_AUDIO_CACHE_SIZE] elements
     *
     * The key is the hash of the triple (TranslationEngine, LanguageCode, Text)
     */
    private val audioFileCache = object : LinkedHashMap<Int, ByteArray>() {
        override fun removeEldestEntry(eldest: Map.Entry<Int?, ByteArray?>?): Boolean {
            return size > MAX_AUDIO_CACHE_SIZE
        }
    }

    fun mostDetectedLanguage(): Language? {
        if (!simTranslationEnabled) return availableLanguages.find { it.code == translation.detectedLanguage }

        val mostDetectedLangCode = translatedTexts.values
            .filter { !it.detectedLanguage.isNullOrEmpty() }
            .ifEmpty { return null }
            .groupBy { it.detectedLanguage }
            .maxBy { it.value.size }
            .key

        return availableLanguages.find { it.code == mostDetectedLangCode }
    }

    private fun getLanguageByPrefKey(key: String): Language? {
        return runCatching {
            JsonHelper.json.decodeFromString<Language>(Preferences.get(key, ""))
        }.getOrNull()
    }

    fun enqueueTranslation() {
        if (!Preferences.get(Preferences.translateAutomatically, true)) return

        val insertedTextTemp = insertedText
        Handler(
            Looper.getMainLooper()
        ).postDelayed(
            {
                if (insertedTextTemp == insertedText) translateNow()
            },
            Preferences.get(
                Preferences.fetchDelay,
                800f
            ).toLong()
        )
    }

    fun translateNow(cancelOnUnsupportedLanguages: Boolean = true) {
        if (insertedText.isEmpty() || targetLanguage == sourceLanguage) {
            translation = Translation("")
            return
        }
        saveSelectedLanguages()

        // check if engine supports the provided language
        // only run if languages were already loaded from the engine
        if (cancelOnUnsupportedLanguages && !languagesLoadInProgress) {
            if ((sourceLanguage.code.isEmpty() && !engine.supportsLanguageDetection) ||
                (sourceLanguage.code.isNotEmpty() && availableLanguages.none { it.code == sourceLanguage.code })
            ) {
                viewModelScope.launch {
                    _apiError.emit(UnsupportedLanguageException(sourceLanguage))
                }
                return
            }

            // target language is not supported
            if (availableLanguages.none { it.code == targetLanguage.code }) {
                viewModelScope.launch {
                    _apiError.emit(UnsupportedLanguageException(targetLanguage))
                }
                return
            }
        }

        translating = true

        // reset translations
        translatedTexts = App.translationEngines
            .associate { it.name to Translation("") }

        viewModelScope.launch(Dispatchers.IO) {
            val translation = try {
                engine.translate(
                    insertedText,
                    sourceLanguage.code.takeIf { it.isNotEmpty() },
                    targetLanguage.code
                )
            } catch (e: Exception) {
                Log.e("error", e.message.toString())
                _apiError.emit(e)
                translating = false
                return@launch
            }
            translating = false

            if (insertedText.isNotEmpty()) {
                this@TranslationModel.translation = translation
                translatedTexts = translatedTexts.toMutableMap().also {
                    it[engine.name] = translation
                }.toMap()
                saveToHistory()
            }
        }

        if (simTranslationEnabled) simTranslation()
    }

    private fun simTranslation() = viewModelScope.launch(Dispatchers.IO) {
        // cancel old jobs from previous translation
        simTranslationJobs.forEach { if (it.isActive) it.cancel() }

        simTranslationJobs = enabledSimEngines
            .filter { it != engine }
            .map {
                async {
                    runCatching {
                        val translation = it.translate(
                            insertedText,
                            sourceLanguage.code.takeIf { c -> c.isNotEmpty() },
                            targetLanguage.code
                        )
                        translatedTexts = translatedTexts.toMutableMap().also { translations ->
                            translations[it.name] = translation
                        }.toMap()
                    }
                }
            }
    }

    private fun saveToHistory() {
        if (!Preferences.get(Preferences.historyEnabledKey, true)) {
            return
        }

        save(HistoryItemType.HISTORY)
    }

    fun saveToFavorites() = save(HistoryItemType.FAVORITE)

    private fun save(itemType: HistoryItemType) {
        val historyItem = HistoryItem(
            sourceLanguageCode = sourceLanguage.code,
            sourceLanguageName = sourceLanguage.name,
            targetLanguageCode = targetLanguage.code,
            targetLanguageName = targetLanguage.name,
            insertedText = insertedText,
            translatedText = translation.translatedText,
            itemType = itemType
        )

        viewModelScope.launch(Dispatchers.IO) {
            // don't create new entry if a similar one exists
            if (Preferences.get(Preferences.skipSimilarHistoryKey, true) && Db.historyDao()
                    .existsSimilar(
                        historyItem.insertedText,
                        historyItem.sourceLanguageCode,
                        historyItem.targetLanguageCode,
                        itemType = itemType
                    )
            ) return@launch

            Db.historyDao().insertAll(historyItem)
        }
    }

    fun clearTranslation() {
        insertedText = ""
        translation = Translation("")
        translating = false
    }

    private fun fetchLanguages() {
        languagesLoadInProgress = true

        viewModelScope.launch {
            val languages = try {
                Log.e("engine", engine.name)
                engine.getLanguages().sortedBy { it.name }
                    .also { Log.d("languages by ${engine.name}", it.toString()) }
            } catch (e: Exception) {
                Log.e("Fetching languages", e.toString())
                _apiError.emit(e)
                return@launch
            }
            this@TranslationModel.availableLanguages = languages
            sourceLanguage = replaceLanguageName(sourceLanguage)
            targetLanguage = replaceLanguageName(targetLanguage)

            languagesLoadInProgress = false
        }
    }

    private fun replaceLanguageName(language: Language): Language {
        return availableLanguages.firstOrNull { it.code == language.code } ?: language
    }

    private fun getCurrentEngine() = App.translationEngines.find {
        it.name == Preferences.get(
            Preferences.selectedEngineKey,
            App.translationEngines.first().name
        )
    } ?: App.translationEngines.first()

    fun setCurrentEngine(engine: TranslationEngine) {
        Preferences.put(Preferences.selectedEngineKey, engine.name)
        this.engine = engine
    }

    private fun getEnabledEngines() = App.translationEngines.filter {
        Preferences.isSimultaneousTranslationEnabled(it)
    }

    fun refresh() {
        val newSelectedEngine = getCurrentEngine()
        if (newSelectedEngine != engine) {
            engine = newSelectedEngine
            enqueueTranslation()
        }

        enabledSimEngines = getEnabledEngines()
        simTranslationEnabled = Preferences.get(Preferences.simultaneousTranslationKey, false)

        fetchLanguages()

        fetchBookmarkedLanguages()
    }

    private fun fetchBookmarkedLanguages() = viewModelScope.launch(Dispatchers.IO) {
        bookmarkedLanguages = Db.languageBookmarksDao().getAll().map(DbLanguage::toLanguage)
    }

    fun processImage(context: Context, image: Bitmap) = viewModelScope.launch {
        if (!TessHelper.areLanguagesDownloaded(context)) {
            context.toastFromMainThread(R.string.init_tess_first)
            return@launch
        }

        withContext(Dispatchers.IO) {
            // in the beginning, only show the detected texts and not its translation
            annotatedBitmap = TessHelper.getText(context, image, sourceLanguage.code)?.let { (text, components) ->
                AnnotatedBitmap(
                    image = image,
                    components = components,
                    fullText = text
                )
            }

            // asynchronously translate the image components
            annotatedBitmapTranslationsLoading = true
            val translatedComponents = annotatedBitmap?.components.orEmpty().map { (rect, text) ->
                async {
                    runCatching {
                        rect to engine.translate(
                            text,
                            sourceLanguage.code.takeIf { it.isNotEmpty() },
                            targetLanguage.code
                        ).translatedText
                    }.getOrNull()
                }
            }.awaitAll().filterNotNull().toMap()
            annotatedBitmap = annotatedBitmap?.copy(components = translatedComponents)
             annotatedBitmapTranslationsLoading = false
        }
    }

    fun saveSelectedLanguages() {
        Preferences.put(
            Preferences.sourceLanguage,
            JsonHelper.json.encodeToString(sourceLanguage)
        )
        Preferences.put(
            Preferences.targetLanguage,
            JsonHelper.json.encodeToString(targetLanguage)
        )
    }

    fun swapLanguages() {
        if (availableLanguages.isEmpty()) return

        val temp = if (sourceLanguage.code.isEmpty()) {
            mostDetectedLanguage() ?: return
        } else {
            sourceLanguage
        }
        sourceLanguage = targetLanguage
        targetLanguage = temp

        if (translation.translatedText.isNotEmpty()) {
            insertedText = translation.translatedText
            translation = Translation("")
        }

        translateNow()
    }

    fun playAudio(languageCode: String, text: String) {
        releaseMediaPlayer()

        viewModelScope.launch {
            val requestId = Triple(engine, languageCode, text).hashCode()

            val rawAudioBytes = if (audioFileCache.containsKey(requestId)) {
                audioFileCache[requestId]!!
            } else {
                runCatching {
                    withContext(Dispatchers.IO) {
                        engine.getAudioFile(languageCode, text)
                    }
                }.getOrNull() ?: return@launch
            }
            audioFileCache[requestId] = rawAudioBytes

            audioFile = withContext(Dispatchers.IO) {
                File.createTempFile("tts-voice", ".mp3")
            }.apply {
                writeBytes(rawAudioBytes)
            }

            val audioFile = audioFile ?: return@launch
            mediaPlayer = MediaPlayer().apply {
                setOnCompletionListener {
                    releaseMediaPlayer()
                }

                setDataSource(audioFile.absolutePath)

                runCatching {
                    prepare()
                    start()
                }
            }
        }
    }

    private fun releaseMediaPlayer() {
        audioFile?.delete()
        audioFile = null
        mediaPlayer?.release()
        mediaPlayer = null
    }

    companion object {
        private const val MAX_AUDIO_CACHE_SIZE = 10
    }
}

class UnsupportedLanguageException(val language: Language) :
    Exception("Language $language not supported by currently selected translation engine")

data class AnnotatedBitmap(
    val image: Bitmap,
    val components: Map<Rect, String>,
    val fullText: String,
)