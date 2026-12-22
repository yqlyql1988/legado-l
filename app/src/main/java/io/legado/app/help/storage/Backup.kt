package io.legado.app.help.storage

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookMemo
import io.legado.app.data.entities.BookMemoCard
import io.legado.app.data.entities.BookMemoCardImage
import io.legado.app.data.entities.BookMemoCategory
import io.legado.app.data.entities.BookMemoCategoryOverride
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.AppWebDav
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.ReadingNotes
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ReplacePreviewConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.model.BookCover
import io.legado.app.utils.FileUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.LogUtils
import io.legado.app.utils.compress.ZipUtils
import io.legado.app.utils.createFolderIfNotExist
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.externalFiles
import io.legado.app.utils.getFile
import io.legado.app.utils.isContentScheme
import io.legado.app.utils.normalizeFileName
import io.legado.app.utils.openOutputStream
import io.legado.app.utils.outputStream
import io.legado.app.utils.writeToOutputStream
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import io.legado.app.model.VideoPlay.VIDEO_PREF_NAME

private data class BookMemoBackupData(
    val books: List<Book>,
    val memos: List<BookMemo>,
    val cards: List<BookMemoCard>,
    val cardImages: List<BookMemoCardImage>,
    val categories: List<BookMemoCategory>,
    val categoryOverrides: List<BookMemoCategoryOverride>,
)

internal fun selectedBackupFileNames(isEnabled: (String) -> Boolean): List<String> =
    buildList {
        if (isEnabled(BackupConfig.bookshelfContentKey)) {
            addAll(listOf("bookshelf.json", "bookGroup.json", "bookMemo.json",
                "bookMemoCard.json", "bookMemoCardImage.json", "bookMemoCategory.json", "bookMemoCategoryOverride.json"))
        }
        if (isEnabled(BackupConfig.annotationContentKey)) {
            addAll(listOf("bookmark.json", "highlight.json", "highlightRule.json",
                "highlightTag.json", "highlightTagLink.json", "highlightTagOrder.json",
                "bookmarkTagLink.json", "bookmarkTagOrder.json",
                ReadingNotes.LOCATION_FILE, ReadingNotes.SOURCE_FILE))
        }
        if (isEnabled(BackupConfig.sourceContentKey)) {
            addAll(listOf("bookSource.json", "rssSources.json", "rssStar.json", "sourceSub.json"))
        }
        if (isEnabled(BackupConfig.cookieContentKey)) {
            add(BackupConfig.cookieFileName)
        }
        if (isEnabled(BackupConfig.runtimeSourceCacheContentKey)) {
            add(BackupConfig.runtimeSourceCacheFileName)
        }
        if (isEnabled(BackupConfig.ruleContentKey)) {
            addAll(
                listOf(
                    "replaceRule.json",
                    "txtTocRule.json",
                    "httpTTS.json",
                    "keyboardAssists.json",
                    "dictRule.json",
                    "autoTask.json",
                    "servers.json",
                    DirectLinkUpload.ruleFileName,
                    BookCover.configFileName,
                )
            )
        }
        if (isEnabled(BackupConfig.historyContentKey)) {
            addAll(listOf("readRecord.json", "searchHistory.json"))
            addAll(listOf("readRecordDaily.json", "readStatisticsState.json"))
            add("readRecordHistory.json")
            add("readRecordHourly.json")
        }
        if (isEnabled(BackupConfig.bookReviewContentKey)) {
            add("bookReview.json")
            add("bookReviewDeletion.json")
        }
        if (isEnabled(BackupConfig.settingContentKey)) {
            addAll(
                listOf(
                    ReadBookConfig.configFileName,
                    ReadBookConfig.shareConfigFileName,
                    ThemeConfig.configFileName,
                    "config.xml",
                    "videoConfig.xml",
                )
            )
        }
    }

internal val lanTransferIgnoredPrefKeys = setOf(
    PreferKey.remoteServerId,
    PreferKey.webDavUrl,
    PreferKey.webDavAccount,
    PreferKey.webDavPassword,
    PreferKey.webDavDir,
)

/**
 * 备份
 */
object Backup {

    val backupPath: String by lazy {
        appCtx.filesDir.getFile("backup").createFolderIfNotExist().absolutePath
    }
    val zipFilePath = "${appCtx.externalFiles.absolutePath}${File.separator}tmp_backup.zip"

    private const val TAG = "Backup"

    private fun getNowZipFileName(): String {
        val backupDate = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
            .format(Date(System.currentTimeMillis()))
        val deviceName = AppConfig.webDavDeviceName
        return if (deviceName?.isNotBlank() == true) {
            "backup${backupDate}-${deviceName}.zip"
        } else {
            "backup${backupDate}.zip"
        }.normalizeFileName()
    }

    internal fun shouldBackup(now: Long = System.currentTimeMillis()): Boolean {
        return now - LocalConfig.lastBackup >= TimeUnit.DAYS.toMillis(AppConfig.autoBackupIntervalDays.toLong())
    }

    fun autoBack(context: Context) {
        if (!AppConfig.autoBackup || !shouldBackup()) return
        Coroutine.async {
            autoBackupLocked(context)
        }.onError {
            AppLog.put("自动备份失败\n${it.localizedMessage}")
        }
    }

    internal suspend fun autoBackupLocked(context: Context) {
        backupRestoreMutex.withLock {
            if (AppConfig.autoBackup && shouldBackup()) {
                withContext(IO) {
                    check(backup(context, AppConfig.backupPath, uploadWebDav = AppConfig.autoBackupWebDav)) {
                        "生成备份失败"
                    }
                }
            }
        }
    }

    suspend fun backupLocked(context: Context, path: String?, uploadWebDav: Boolean = true) {
        backupRestoreMutex.withLock {
            withContext(IO) {
                check(backup(context, path, uploadWebDav = uploadWebDav)) { "生成备份失败" }
            }
        }
    }

    suspend fun backupForLanTransferLocked(context: Context): File {
        return backupRestoreMutex.withLock {
            withContext(IO) {
                val directory = File(
                    context.cacheDir,
                    "lan_backup/send/${UUID.randomUUID()}",
                ).apply {
                    check(mkdirs() || isDirectory) { "无法创建传输目录" }
                }
                val workingZipFile = File(directory, "tmp_backup.zip")
                try {
                    backup(
                        context,
                        directory.absolutePath,
                        lanTransfer = true,
                        workingZipFile = workingZipFile,
                    )
                    directory.listFiles()
                        ?.singleOrNull { it.isFile && it.extension.equals("zip", true) }
                        ?: throw NoStackTraceException("生成局域网备份失败")
                } catch (error: Throwable) {
                    directory.deleteRecursively()
                    FileUtils.delete(backupPath)
                    throw error
                }
            }
        }
    }

    suspend fun backupBeforeLanRestoreLocked(context: Context) {
        backupRestoreMutex.withLock {
            withContext(IO) {
                check(
                    backup(
                        context,
                        AppConfig.backupPath,
                        uploadWebDav = false,
                        contentKeys = BackupConfig.contentKeys
                            .filterNotTo(hashSetOf()) {
                                it == BackupConfig.cookieContentKey ||
                                    it == BackupConfig.runtimeSourceCacheContentKey
                            },
                    )
                ) { "生成恢复前备份失败" }
            }
        }
    }

    private suspend fun backup(
        context: Context,
        path: String?,
        lanTransfer: Boolean = false,
        uploadWebDav: Boolean = !lanTransfer,
        contentKeys: Set<String>? = null,
        workingZipFile: File = File(zipFilePath),
    ): Boolean {
        LogUtils.d(TAG, "开始备份 path:$path")
        val enabledContentKeys = contentKeys?.toMutableSet()
            ?: BackupConfig.contentKeys.filterTo(hashSetOf()) {
                BackupConfig.contentIsEnabled(it)
            }
        if (lanTransfer) {
            enabledContentKeys.remove(BackupConfig.cookieContentKey)
            enabledContentKeys.remove(BackupConfig.runtimeSourceCacheContentKey)
        }
        val password = LocalConfig.password
        if (password.isNullOrBlank()) {
            when {
                BackupConfig.cookieContentKey in enabledContentKeys -> {
                    throw NoStackTraceException(
                        appCtx.getString(R.string.cookie_backup_password_required)
                    )
                }

                BackupConfig.runtimeSourceCacheContentKey in enabledContentKeys -> {
                    throw NoStackTraceException(
                        appCtx.getString(R.string.source_variables_backup_password_required)
                    )
                }
            }
        }
        val aes = BackupAES(password)
        FileUtils.delete(backupPath)
        val backupPersistedCovers = BackupConfig.persistedCoverContentKey in enabledContentKeys
        val backupOtherCovers = BackupConfig.otherCoverContentKey in enabledContentKeys
        val backupBackgrounds = BackupConfig.backgroundContentKey in enabledContentKeys
        val readConfigSnapshot = ReadBookConfig.configList.map { it.copy() }
        val shareReadConfigSnapshot = ReadBookConfig.shareConfig.copy()
        val backgroundPaths = if (backupBackgrounds) {
            arrayListOf<String>().apply {
                (readConfigSnapshot + shareReadConfigSnapshot).forEach { config ->
                    if (config.bgType == 2) add(config.bgStr)
                    if (config.bgTypeNight == 2) add(config.bgStrNight)
                    if (config.bgTypeEInk == 2) add(config.bgStrEInk)
                }
            }
        } else {
            emptyList()
        }
        val backupData = appDb.runInTransaction(Callable {
            BookMemoBackupData(
                appDb.bookDao.all,
                appDb.bookMemoDao.all(),
                appDb.bookMemoCardDao.all(),
                appDb.bookMemoCardImageDao.all(),
                appDb.bookMemoCategoryDao.all(),
                appDb.bookMemoCategoryOverrideDao.all(),
            )
        })
        val books = backupData.books
        val memos = backupData.memos
        val memoCards = backupData.cards
        val memoCardImages = backupData.cardImages
        val memoCategories = backupData.categories
        val memoCategoryOverrides = backupData.categoryOverrides
        writeListToJson(
            books.map { book ->
                book.copy(
                    persistedCoverUrl = book.persistedCoverUrl
                        .takeIf { backupPersistedCovers },
                    variable = book.variable.takeUnless { lanTransfer },
                )
            },
            "bookshelf.json",
            backupPath,
        )
        writeListToJson(memos, "bookMemo.json", backupPath, writeEmpty = true)
        writeListToJson(memoCards, "bookMemoCard.json", backupPath, writeEmpty = true)
        writeListToJson(memoCardImages, "bookMemoCardImage.json", backupPath, writeEmpty = true)
        writeListToJson(memoCategories, "bookMemoCategory.json", backupPath, writeEmpty = true)
        writeListToJson(memoCategoryOverrides, "bookMemoCategoryOverride.json", backupPath, writeEmpty = true)
        val annotationFiles = appDb.runInTransaction(Callable {
            val highlights = appDb.bookHighlightDao.all
            val bookmarks = appDb.bookmarkDao.all
            val highlightIds = highlights.mapTo(hashSetOf()) { it.time }
            val bookmarkIds = bookmarks.mapTo(hashSetOf()) { it.time }
            linkedMapOf(
                "bookmark.json" to bookmarks,
                "highlight.json" to highlights,
                "highlightTag.json" to appDb.highlightTagDao.all(),
                "highlightTagLink.json" to appDb.highlightTagDao.links(),
                "highlightTagOrder.json" to appDb.highlightTagDao.orders(),
                "bookmarkTagLink.json" to appDb.bookmarkTagDao.links(),
                "bookmarkTagOrder.json" to appDb.bookmarkTagDao.orders(),
                ReadingNotes.LOCATION_FILE to appDb.readingNoteDao.locations().filter {
                    it.kind == "highlight" && it.noteTime in highlightIds ||
                        it.kind == "bookmark" && it.noteTime in bookmarkIds
                },
                ReadingNotes.SOURCE_FILE to appDb.readingNoteDao.sources()
            )
        })
        annotationFiles.forEach { (fileName, entries) ->
            writeListToJson(entries, fileName, backupPath, writeEmpty = true)
        }
        writeListToJson(
            appDb.highlightRuleDao.all,
            "highlightRule.json",
            backupPath,
            writeEmpty = true
        )
        writeListToJson(appDb.bookGroupDao.all, "bookGroup.json", backupPath)
        writeListToJson(appDb.bookSourceDao.all, "bookSource.json", backupPath)
        writeListToJson(appDb.rssSourceDao.all, "rssSources.json", backupPath)
        writeListToJson(appDb.rssStarDao.all, "rssStar.json", backupPath)
        writeListToJson(
            ReplacePreviewConfig.withSamples(appDb.replaceRuleDao.all),
            "replaceRule.json",
            backupPath
        )
        val includeReadRecordCovers = BackupConfig.readRecordCoverContentKey in enabledContentKeys &&
            BackupConfig.historyContentKey in enabledContentKeys
        val history = appDb.runInTransaction(java.util.concurrent.Callable {
            io.legado.app.help.book.ReadStatisticsBackup(
                appDb.readRecordDao.all,
                appDb.readRecordDao.allDaily(),
                appDb.readRecordDao.statisticsStates(),
                appDb.readRecordDao.allHistory(),
                appDb.readRecordDao.allHourly(),
            )
        })
        writeListToJson(
            prepareReadRecordBackup(history.records, appCtx.externalFiles, File(backupPath), includeReadRecordCovers),
            "readRecord.json", backupPath, writeEmpty = true,
        )
        writeListToJson(history.daily, "readRecordDaily.json", backupPath, writeEmpty = true)
        writeListToJson(history.states, "readStatisticsState.json", backupPath, writeEmpty = true)
        writeListToJson(history.history, "readRecordHistory.json", backupPath, writeEmpty = true)
        writeListToJson(history.hourly, "readRecordHourly.json", backupPath, writeEmpty = true)
        writeListToJson(appDb.searchKeywordDao.all, "searchHistory.json", backupPath)
        writeListToJson(appDb.bookReviewDao.all(), "bookReview.json", backupPath, writeEmpty = true)
        writeListToJson(appDb.bookReviewDao.deletions(), "bookReviewDeletion.json", backupPath, writeEmpty = true)
        writeListToJson(appDb.ruleSubDao.all, "sourceSub.json", backupPath)
        writeListToJson(appDb.txtTocRuleDao.all, "txtTocRule.json", backupPath)
        writeListToJson(appDb.httpTTSDao.all, "httpTTS.json", backupPath)
        writeListToJson(appDb.keyboardAssistsDao.all, "keyboardAssists.json", backupPath)
        writeListToJson(appDb.dictRuleDao.all, "dictRule.json", backupPath)
        writeListToJson(appDb.autoTaskRuleDao.all(), "autoTask.json", backupPath)
        GSON.toJson(appDb.serverDao.all).let { json ->
            aes.runCatching {
                encryptBase64(json)
            }.getOrDefault(json).let {
                FileUtils.createFileIfNotExist(backupPath + File.separator + "servers.json")
                    .writeText(it)
            }
        }
        if (BackupConfig.cookieContentKey in enabledContentKeys) {
            val encryptedCookies = aes.encryptBase64(GSON.toJson(appDb.cookieDao.all))
            FileUtils.createFileIfNotExist(
                backupPath + File.separator + BackupConfig.cookieFileName
            ).writeText(encryptedCookies)
        }
        if (BackupConfig.runtimeSourceCacheContentKey in enabledContentKeys) {
            val runtimeCaches = appDb.cacheDao.getRuntimeSourceCaches(System.currentTimeMillis())
            val encryptedRuntimeCaches = aes.encryptBase64(GSON.toJson(runtimeCaches))
            FileUtils.createFileIfNotExist(
                backupPath + File.separator + BackupConfig.runtimeSourceCacheFileName
            ).writeText(encryptedRuntimeCaches)
        }
        currentCoroutineContext().ensureActive()
        GSON.toJson(readConfigSnapshot).let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + ReadBookConfig.configFileName)
                .writeText(it)
        }
        GSON.toJson(shareReadConfigSnapshot).let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + ReadBookConfig.shareConfigFileName)
                .writeText(it)
        }
        GSON.toJson(ThemeConfig.configList).let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + ThemeConfig.configFileName)
                .writeText(it)
        }
        DirectLinkUpload.getConfig()?.takeUnless { lanTransfer }?.let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + DirectLinkUpload.ruleFileName)
                .writeText(GSON.toJson(it))
        }
        BookCover.getConfig()?.let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + BookCover.configFileName)
                .writeText(GSON.toJson(it))
        }
        currentCoroutineContext().ensureActive()
        val preferenceSnapshot = HashMap<String, Any?>(appCtx.defaultSharedPreferences.all)
        val coverFontBackups = listOf(
            PreferKey.coverFont to BookCover.fontBackupFileName,
            PreferKey.coverFontN to BookCover.fontNightBackupFileName,
        )
        coverFontBackups.forEach { (key, _) ->
            (preferenceSnapshot[key] as? String)?.takeIf { it.isNotBlank() }?.let {
                if (!File(it).exists()) preferenceSnapshot[key] = ""
            }
        }
        writePreferenceSnapshot(appCtx, backupPath, "config") {
            putInt("readRecordSort", LocalConfig.getInt("readRecordSort", 0))
            preferenceSnapshot.forEach { (key, value) ->
                if (BackupConfig.keyIsNotIgnore(key) &&
                    (!lanTransfer || key !in lanTransferIgnoredPrefKeys)
                ) {
                    when (key) {
                        PreferKey.webDavPassword -> {
                            putString(key, aes.runCatching {
                                encryptBase64(value.toString())
                            }.getOrDefault(value.toString()))
                        }

                        else -> when (value) {
                            is Int -> putInt(key, value)
                            is Boolean -> putBoolean(key, value)
                            is Long -> putLong(key, value)
                            is Float -> putFloat(key, value)
                            is String -> putString(key, value)
                            is Set<*> -> {
                                @Suppress("UNCHECKED_CAST")
                                putStringSet(key, value as Set<String>)
                            }
                        }
                    }
                }
            }
        }
        currentCoroutineContext().ensureActive()
        writePreferenceSnapshot(appCtx, backupPath, "videoConfig") {
            appCtx.getSharedPreferences(VIDEO_PREF_NAME, Context.MODE_PRIVATE).all.forEach { (key, value) ->
                when (value) {
                    is Int -> putInt(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    is String -> putString(key, value)
                    is Set<*> -> {
                        @Suppress("UNCHECKED_CAST")
                        putStringSet(key, value as Set<String>)
                    }
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val zipFileName = getNowZipFileName()
        val paths = ArrayList(selectedBackupFileNames(enabledContentKeys::contains))
        coverFontBackups.forEach { (key, backupFileName) ->
            if (BackupConfig.settingContentKey in enabledContentKeys &&
                BackupConfig.keyIsNotIgnore(key)
            ) {
                (preferenceSnapshot[key] as? String)?.takeIf { it.isNotBlank() }
                    ?.let { fontPath ->
                        val fontBackup = File(backupPath, backupFileName)
                        val fontFile = File(fontPath)
                        check(fontFile.isFile) { "Invalid cover font: $fontPath" }
                        fontFile.copyTo(fontBackup, overwrite = true)
                        paths.add(backupFileName)
                    }
            }
        }
        if (lanTransfer) {
            paths.removeAll(listOf("servers.json", DirectLinkUpload.ruleFileName))
        }
        for (i in 0 until paths.size) {
            paths[i] = backupPath + File.separator + paths[i]
        }
        paths.addAll(
            prepareBackupMediaDirectories(
                appCtx.externalFiles,
                File(backupPath),
                backgroundPaths,
                backupPersistedCovers,
                backupOtherCovers,
                backupBackgrounds,
                includeMemoImages = BackupConfig.bookshelfContentKey in enabledContentKeys,
            ).map { it.absolutePath }
        )
        FileUtils.delete(workingZipFile.absolutePath)
        if (includeReadRecordCovers) {
            File(backupPath, readRecordCoverDirectory).takeIf { it.isDirectory }?.let {
                paths.add(it.absolutePath)
            }
        }
        FileUtils.delete(workingZipFile.absolutePath.replace("tmp_", ""))
        val backupFileName = if (AppConfig.onlyLatestBackup) {
            "backup.zip"
        } else {
            zipFileName
        }
        try {
            val include = memoBackupFilter(memoCardImages)
            if (!ZipUtils.zipFiles(paths, workingZipFile.absolutePath, null, include)) return false
            when {
                path.isNullOrBlank() -> {
                    copyBackup(workingZipFile, context.externalFiles, backupFileName)
                }

                path.isContentScheme() -> {
                    copyBackup(workingZipFile, context, path.toUri(), backupFileName)
                }

                else -> {
                    copyBackup(workingZipFile, File(path), backupFileName)
                }
            }
            if (uploadWebDav) {
                AppWebDav.backUpWebDav(zipFileName)
                if (backupBackgrounds) {
                    backgroundPaths.map {
                        if (it.contains(File.separator)) File(it) else appCtx.externalFiles.getFile("bg", it)
                    }.let { AppWebDav.upBgs(it.toTypedArray()) }
                }
            }
            currentCoroutineContext().ensureActive()
            if (!lanTransfer) LocalConfig.lastBackup = System.currentTimeMillis()
            return true
        } finally {
            FileUtils.delete(backupPath)
            FileUtils.delete(workingZipFile.absolutePath)
        }
    }

    private suspend fun writeListToJson(
        list: List<Any>,
        fileName: String,
        path: String,
        writeEmpty: Boolean = false
    ) {
        currentCoroutineContext().ensureActive()
        withContext(IO) {
            if (list.isNotEmpty() || writeEmpty) {
                LogUtils.d(TAG, "阅读备份 $fileName 列表大小 ${list.size}")
                val file = FileUtils.createFileIfNotExist(path + File.separator + fileName)
                file.outputStream().buffered().use {
                    GSON.writeToOutputStream(it, list)
                }
                LogUtils.d(TAG, "阅读备份 $fileName 写入大小 ${file.length()}")
            } else {
                LogUtils.d(TAG, "阅读备份 $fileName 列表为空")
            }
        }
    }

    @Throws(Exception::class)
    @Suppress("SameParameterValue")
    private fun copyBackup(source: File, context: Context, uri: Uri, fileName: String) {
        val treeDoc = DocumentFile.fromTreeUri(context, uri)!!
        treeDoc.findFile(fileName)?.delete()
        val fileDoc = treeDoc.createFile("", fileName)
            ?: throw NoStackTraceException("创建文件失败")
        val outputS = fileDoc.openOutputStream()
            ?: throw NoStackTraceException("打开OutputStream失败")
        outputS.use {
            FileInputStream(source).use { inputS ->
                inputS.copyTo(outputS)
            }
        }
    }

    @Throws(Exception::class)
    @Suppress("SameParameterValue")
    private fun copyBackup(source: File, rootFile: File, fileName: String) {
        FileInputStream(source).use { inputS ->
            val file = FileUtils.createFileIfNotExist(rootFile, fileName)
            FileOutputStream(file).use { outputS ->
                inputS.copyTo(outputS)
            }
        }
    }

    fun clearCache() {
        if (!backupRestoreMutex.tryLock()) return
        try {
            FileUtils.delete(backupPath)
            FileUtils.delete(zipFilePath)
            File(appCtx.cacheDir, "lan_backup").deleteRecursively()
        } finally {
            backupRestoreMutex.unlock()
        }
    }
}
