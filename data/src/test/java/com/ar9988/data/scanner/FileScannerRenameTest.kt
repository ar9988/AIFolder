package com.ar9988.data.scanner

import com.ar9988.data.repository.local.LocalDataSource
import com.ar9988.data.utility.FileHashExtractor
import com.ar9988.domain.model.FileSortType
import com.ar9988.domain.model.Resource
import com.ar9988.domain.model.SearchSensitivity
import com.ar9988.domain.model.Settings
import com.ar9988.domain.model.TagSortType
import com.ar9988.domain.repository.SettingsRepository
import com.ar9988.domain.usecase.common.SettingsUseCase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

/**
 * 앱 밖에서 이름을 바꾼 뒤 다시 스캔해도 같은 행(같은 id)이 이어지는지.
 *
 * 태그는 id 에 붙어 있다. id 가 바뀌면 옛 행이 지워지면서 태그도 CASCADE 로 사라진다.
 * 그래서 "id 가 그대로인가" 가 곧 "태그가 남는가" 다.
 */
class FileScannerRenameTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val db = InMemoryLocalDataSource()
    private val scanner = FileScanner(db, FileHashExtractor(), NoMimeTypes, SettingsUseCase(DefaultSettings), 1)

    @Test
    fun `폴더 이름을 바꿔도 폴더와 안쪽 항목의 id 가 그대로다`() = runBlocking {
        val photos = File(temp.root, "Photos").apply { mkdir() }
        File(photos, "a.jpg").writeText("a")
        File(photos, "sub").mkdir()
        File(photos, "sub/b.jpg").writeText("bb")
        scan()
        val before = db.idsByRelativePath()

        assertTrue(photos.renameTo(File(temp.root, "Trips")))
        scan()
        val after = db.idsByRelativePath()

        assertEquals(before["Photos"], after["Trips"])
        assertEquals(before["Photos/a.jpg"], after["Trips/a.jpg"])
        assertEquals(before["Photos/sub"], after["Trips/sub"])
        assertEquals(before["Photos/sub/b.jpg"], after["Trips/sub/b.jpg"])
        assertTrue(after.keys.none { it.startsWith("Photos") })
    }

    @Test
    fun `파일 이름을 바꿔도 id 가 그대로다`() = runBlocking {
        val doc = File(temp.root, "draft.pdf").apply { writeText("content") }
        scan()
        val before = db.idsByRelativePath()

        assertTrue(doc.renameTo(File(temp.root, "report.pdf")))
        scan()
        val after = db.idsByRelativePath()

        assertEquals(before["draft.pdf"], after["report.pdf"])
        assertNull(after["draft.pdf"])
        assertEquals("pdf", db.byRelativePath("report.pdf")!!.extension)
    }

    @Test
    fun `정말 지운 폴더는 이어받지 않고 지운다`() = runBlocking {
        val photos = File(temp.root, "Photos").apply { mkdir() }
        File(photos, "a.jpg").writeText("a")
        scan()
        val before = db.idsByRelativePath()

        photos.deleteRecursively()
        File(temp.root, "Other").apply { mkdir() }
        File(temp.root, "Other/z.txt").writeText("z")
        scan()
        val after = db.idsByRelativePath()

        assertTrue(after.keys.none { it.startsWith("Photos") })
        assertTrue(after["Other"] !in before.values)
    }

    // ── 도우미 ──

    private suspend fun scan() {
        scanner.scanDirectory(temp.root, db.rootId(temp.root), fullRescan = true).toList()
    }

    private object NoMimeTypes : MimeTypeProvider {
        override fun getMimeType(extension: String): String? = null
    }

    private object DefaultSettings : SettingsRepository {
        override val settingsFlow: Flow<Settings> = flowOf(
            Settings(
                showHiddenFiles = false,
                autoScanOnLaunch = false,
                dragDownScan = false,
                excludedExtensions = emptyList(),
                excludedFolders = emptyList(),
                searchSensitivity = SearchSensitivity.NORMAL,
                fileSortType = FileSortType.entries.first(),
                tagSortType = TagSortType.entries.first(),
                isFileSortAscending = true,
                isTagSortAscending = true,
            )
        )

        override suspend fun updateSettings(transform: (Settings) -> Settings) = Unit
        override fun getDefaultExcludedFolders(): List<String> = emptyList()
    }

    /**
     * 스캐너가 쓰는 만큼만 흉내 낸 DB. 경로 유일성과 ON DELETE CASCADE 를 실제 스키마처럼 지킨다.
     * 경로 구분자는 실행하는 플랫폼의 것을 쓴다. 실제 DAO 는 안드로이드라 '/' 를 쓴다.
     */
    private class InMemoryLocalDataSource : LocalDataSource by unsupported() {
        private val rows = linkedMapOf<Long, Resource>()
        private var nextId = 1L
        private var root: File? = null

        fun rootId(rootFile: File): Long {
            root = rootFile
            rows.values.firstOrNull { it.path == rootFile.absolutePath }?.let { return it.id }
            return insert(
                Resource(
                    name = rootFile.name, path = rootFile.absolutePath, isDirectory = true,
                    size = 0, parentId = null, lastModified = 0, fileHash = null,
                    mimeType = null, extension = null,
                )
            )
        }

        fun idsByRelativePath(): Map<String, Long> =
            rows.values.filter { it.path != root!!.absolutePath }.associate { relative(it) to it.id }

        fun byRelativePath(path: String): Resource? = rows.values.firstOrNull { relative(it) == path }

        private fun relative(resource: Resource) =
            File(resource.path).relativeTo(root!!).path.replace(File.separatorChar, '/')

        private fun insert(resource: Resource): Long {
            rows.values.firstOrNull { it.path == resource.path }?.let { existing ->
                rows[existing.id] = resource.copy(id = existing.id)
                return existing.id
            }
            val id = nextId++
            rows[id] = resource.copy(id = id)
            return id
        }

        override suspend fun insertResource(resource: Resource): Long = insert(resource)
        override suspend fun insertAll(resources: List<Resource>) = resources.forEach { insert(it) }
        override suspend fun updateAll(updated: List<Resource>) = updated.forEach { rows[it.id] = it }
        override suspend fun getResourceByPath(path: String) = rows.values.firstOrNull { it.path == path }
        override suspend fun getResourcesInFolderOnce(parentId: Long?) =
            rows.values.filter { it.parentId == parentId }

        override suspend fun getAllDirectories() = rows.values.filter { it.isDirectory }

        override suspend fun deleteAll(resources: List<Resource>) {
            val doomed = resources.map { it.id }.toMutableList()
            while (doomed.isNotEmpty()) {
                val id = doomed.removeAt(doomed.lastIndex)
                rows.remove(id)
                doomed += rows.values.filter { it.parentId == id }.map { it.id }
            }
        }

        override suspend fun updateSubtreePath(oldPath: String, newPath: String) {
            val prefix = oldPath + File.separator
            rows.replaceAll { _, row ->
                if (row.path.startsWith(prefix)) row.copy(path = newPath + row.path.substring(oldPath.length))
                else row
            }
        }
    }

    private companion object {
        fun unsupported(): LocalDataSource = Proxy.newProxyInstance(
            LocalDataSource::class.java.classLoader,
            arrayOf(LocalDataSource::class.java)
        ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as LocalDataSource
    }
}
