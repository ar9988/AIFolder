package com.ar9988.data.repository

import com.ar9988.data.repository.local.LocalDataSource
import com.ar9988.data.scanner.FileScanner
import com.ar9988.data.scanner.MimeTypeProvider
import com.ar9988.data.utility.FileHashExtractor
import com.ar9988.domain.model.DomainError
import com.ar9988.domain.model.Resource
import com.ar9988.domain.model.Settings
import com.ar9988.domain.repository.SettingsRepository
import com.ar9988.domain.usecase.common.SettingsUseCase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

/**
 * 실제 파일을 건드리는 저장소 작업들.
 *
 * 여기서 막는 것들은 틀리면 사용자의 파일이 사라지거나 저장공간이 가득 찬다.
 * 그래서 임시 폴더에 진짜 파일을 만들어 확인한다.
 */
class ResourceRepositoryFileOpsTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val local = FakeLocalDataSource()
    private val repository = ResourceRepositoryImpl(
        localDataSource = local,
        fileScanner = FileScanner(
            local,
            FileHashExtractor(),
            NoMimeTypes,
            SettingsUseCase(NoopSettings),
            1,
        ),
        settingsRepository = NoopSettings,
        mimeTypeProvider = NoMimeTypes,
    )

    // ── 자기 자신 안으로 복사·이동 ──

    @Test
    fun `폴더를 자기 자신 안으로 복사하면 거부한다`() = runBlocking {
        val folder = folderWithFile("A")

        val result = repository.copyResource(listOf(target(folder)), 1L, folder.path)

        assertEquals(DomainError.InvalidDestination, result.exceptionOrNull())
        assertEquals(listOf("a.txt"), folder.list()!!.sorted())
    }

    @Test
    fun `폴더를 자기 하위 폴더 안으로 복사하면 거부한다`() = runBlocking {
        val folder = folderWithFile("A")
        val sub = File(folder, "sub").apply { mkdir() }

        val result = repository.copyResource(listOf(target(folder)), 2L, sub.path)

        assertEquals(DomainError.InvalidDestination, result.exceptionOrNull())
        assertTrue(sub.list()!!.isEmpty())
    }

    @Test
    fun `폴더를 자기 하위 폴더 안으로 옮기면 거부하고 원본은 그대로다`() = runBlocking {
        val folder = folderWithFile("A")
        val sub = File(folder, "sub").apply { mkdir() }

        val result = repository.moveResource(listOf(target(folder)), 2L, sub.path)

        assertEquals(DomainError.InvalidDestination, result.exceptionOrNull())
        assertTrue(File(folder, "a.txt").exists())
        assertTrue(sub.list()!!.isEmpty())
        assertTrue(local.updatedIds.isEmpty())
    }

    @Test
    fun `이름 앞부분만 같은 옆 폴더로는 옮길 수 있다`() = runBlocking {
        // "A2" 는 "A" 로 시작하지만 A 의 하위가 아니다. 문자열 접두사만 보면 잘못 막힌다.
        val folder = folderWithFile("A")
        val sibling = temp.newFolder("A2")

        val result = repository.moveResource(listOf(target(folder)), 3L, sibling.path)

        assertTrue(result.exceptionOrNull().toString(), result.isSuccess)
        assertTrue(File(sibling, "A/a.txt").exists())
        assertFalse(folder.exists())
    }

    @Test
    fun `같은 폴더에 복사하면 사본 이름으로 만든다`() = runBlocking {
        val folder = folderWithFile("A")

        val result = repository.copyResource(listOf(target(folder)), null, temp.root.path)

        assertTrue(result.exceptionOrNull().toString(), result.isSuccess)
        assertTrue(File(temp.root, "A (1)/a.txt").exists())
    }

    // ── 이름 변경 ──

    @Test
    fun `이미 있는 이름으로 바꾸면 거부하고 기존 파일을 덮어쓰지 않는다`() = runBlocking {
        val a = temp.newFile("a.txt").apply { writeText("A") }
        val b = temp.newFile("b.txt").apply { writeText("B") }

        val result = repository.renameResource(Triple(1L, a.path, a.name), "b.txt")

        assertEquals(DomainError.TargetExists, result.exceptionOrNull())
        assertEquals("A", a.readText())
        assertEquals("B", b.readText())
        assertTrue(local.renamed.isEmpty())
    }

    @Test
    fun `색인 갱신이 실패하면 파일 이름도 되돌린다`() = runBlocking {
        val a = temp.newFile("a.txt").apply { writeText("A") }
        local.failRename = true

        val result = repository.renameResource(Triple(1L, a.path, a.name), "c.txt")

        assertTrue(result.isFailure)
        assertTrue(a.exists())
        assertFalse(File(temp.root, "c.txt").exists())
    }

    @Test
    fun `대소문자만 바꾸는 이름 변경은 허용한다`() = runBlocking {
        // 대소문자를 구분하지 않는 저장소에서는 새 이름이 "이미 있다" 고 나오지만 같은 파일이다.
        val a = temp.newFile("a.txt").apply { writeText("A") }

        val result = repository.renameResource(Triple(1L, a.path, a.name), "A.txt")

        // 목록에 보이는 철자는 호스트 파일시스템마다 달라서 확인하지 않는다.
        // 지켜야 하는 건 "거부하지 않는다" 와 "내용을 잃지 않는다" 두 가지다.
        assertTrue(result.exceptionOrNull().toString(), result.isSuccess)
        assertEquals("A.txt", File(local.renamed.single()).name)
        assertEquals("A", File(temp.root, "A.txt").readText())
    }

    // ── 도우미 ──

    private fun folderWithFile(name: String): File =
        temp.newFolder(name).also { File(it, "a.txt").writeText("a") }

    private fun target(file: File) = Triple(1L, file.path, file.name)

    private object NoMimeTypes : MimeTypeProvider {
        override fun getMimeType(extension: String): String? = null
    }

    private object NoopSettings : SettingsRepository {
        override val settingsFlow: Flow<Settings> = emptyFlow()
        override suspend fun updateSettings(transform: (Settings) -> Settings) = Unit
        override fun getDefaultExcludedFolders(): List<String> = emptyList()
    }

    /** 이 테스트가 쓰는 메서드만 구현한다. 나머지를 부르면 바로 드러나게 예외를 던진다. */
    private class FakeLocalDataSource : LocalDataSource by unsupported() {
        val renamed = mutableListOf<String>()
        val updatedIds = mutableListOf<Long>()
        var failRename = false
        private var nextId = 100L

        override suspend fun renameResource(id: Long, newName: String, newPath: String) {
            if (failRename) error("DB 실패")
            renamed += newPath
        }

        override suspend fun updateSubtreePath(oldPath: String, newPath: String) = Unit
        override suspend fun updateAllByIds(updated: List<Triple<Long, String, Long?>>) {
            updatedIds += updated.map { it.first }
        }

        override suspend fun insertResource(resource: Resource): Long = nextId++
        override suspend fun getResourceByPath(path: String): Resource? = null
    }

    private companion object {
        fun unsupported(): LocalDataSource = Proxy.newProxyInstance(
            LocalDataSource::class.java.classLoader,
            arrayOf(LocalDataSource::class.java)
        ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as LocalDataSource
    }
}
