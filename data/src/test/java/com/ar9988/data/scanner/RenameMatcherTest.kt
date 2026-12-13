package com.ar9988.data.scanner

import com.ar9988.data.scanner.RenameMatcher.DeletedEntry
import com.ar9988.data.scanner.RenameMatcher.NewEntry
import com.ar9988.domain.model.Resource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 이름 변경 짝짓기 규칙.
 *
 * 틀리게 짝지으면 엉뚱한 파일에 태그가 옮겨 붙는다. 그래서 "애매하면 짝짓지 않는다" 를
 * 맞히는 것만큼 중요하게 고정해 둔다.
 */
class RenameMatcherTest {

    // ── 파일 ──

    @Test
    fun `크기와 시각이 같은 파일 하나는 이름 변경으로 본다`() {
        val old = file(id = 1, path = "/r/old.pdf", size = 100, time = 5_000)

        val result = RenameMatcher.match(
            listOf(NewEntry("/r/new.pdf", isDirectory = false, size = 100, lastModified = 5_000)),
            listOf(DeletedEntry(old)),
        )

        assertEquals(mapOf("/r/new.pdf" to old), result)
    }

    @Test
    fun `시각이 다르면 다른 파일이다`() {
        val result = RenameMatcher.match(
            listOf(NewEntry("/r/new.pdf", isDirectory = false, size = 100, lastModified = 6_000)),
            listOf(DeletedEntry(file(id = 1, path = "/r/old.pdf", size = 100, time = 5_000))),
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `같은 크기와 시각의 후보가 둘이면 짝짓지 않는다`() {
        val result = RenameMatcher.match(
            listOf(NewEntry("/r/new.pdf", isDirectory = false, size = 100, lastModified = 5_000)),
            listOf(
                DeletedEntry(file(id = 1, path = "/r/a.pdf", size = 100, time = 5_000)),
                DeletedEntry(file(id = 2, path = "/r/b.pdf", size = 100, time = 5_000)),
            ),
        )

        assertTrue(result.isEmpty())
    }

    // ── 폴더 ──

    @Test
    fun `안쪽 항목이 겹치는 폴더는 이름 변경으로 본다`() {
        val old = dir(id = 1, path = "/r/Photos", time = 1_000)

        val result = RenameMatcher.match(
            listOf(newDir("/r/Trips", time = 9_000, "a.jpg", "b.jpg", ".thumbnails")),
            listOf(DeletedEntry(old, setOf("a.jpg", "b.jpg"))),
        )

        assertEquals(mapOf("/r/Trips" to old), result)
    }

    @Test
    fun `안쪽 항목이 절반 미만으로 겹치면 다른 폴더다`() {
        val result = RenameMatcher.match(
            listOf(newDir("/r/Trips", time = 1_000, "a.jpg")),
            listOf(DeletedEntry(dir(id = 1, path = "/r/Photos", time = 1_000), setOf("a.jpg", "b.jpg", "c.jpg"))),
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `여러 폴더가 함께 바뀌어도 가장 많이 겹치는 쪽끼리 짝짓는다`() {
        val photos = dir(id = 1, path = "/r/Photos", time = 0)
        val docs = dir(id = 2, path = "/r/Docs", time = 0)

        val result = RenameMatcher.match(
            listOf(
                newDir("/r/Trips", time = 0, "a.jpg", "b.jpg"),
                newDir("/r/Papers", time = 0, "x.pdf", "y.pdf", "a.jpg"),
            ),
            listOf(
                DeletedEntry(photos, setOf("a.jpg", "b.jpg")),
                DeletedEntry(docs, setOf("x.pdf", "y.pdf")),
            ),
        )

        assertEquals(mapOf("/r/Trips" to photos, "/r/Papers" to docs), result)
    }

    @Test
    fun `점수가 같은 후보가 겨루면 짝짓지 않는다`() {
        val result = RenameMatcher.match(
            listOf(
                newDir("/r/A2", time = 0, "same.txt"),
                newDir("/r/B2", time = 0, "same.txt"),
            ),
            listOf(DeletedEntry(dir(id = 1, path = "/r/A", time = 0), setOf("same.txt"))),
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `빈 폴더는 시각이 같을 때만 짝짓는다`() {
        val old = dir(id = 1, path = "/r/Empty", time = 10_000)

        val matched = RenameMatcher.match(
            listOf(newDir("/r/Renamed", time = 11_000)),
            listOf(DeletedEntry(old)),
        )
        val unmatched = RenameMatcher.match(
            listOf(newDir("/r/Renamed", time = 60_000)),
            listOf(DeletedEntry(old)),
        )

        assertEquals(mapOf("/r/Renamed" to old), matched)
        assertTrue(unmatched.isEmpty())
    }

    @Test
    fun `파일과 폴더는 서로 짝짓지 않는다`() {
        val result = RenameMatcher.match(
            listOf(newDir("/r/folder", time = 5_000)),
            listOf(DeletedEntry(file(id = 1, path = "/r/file", size = 0, time = 5_000))),
        )

        assertTrue(result.isEmpty())
    }

    // ── 도우미 ──

    private fun newDir(path: String, time: Long, vararg children: String) =
        NewEntry(path, isDirectory = true, size = 0, lastModified = time, childNames = children.toSet())

    private fun file(id: Long, path: String, size: Long, time: Long) = Resource(
        id = id, name = path.substringAfterLast('/'), path = path, isDirectory = false,
        size = size, parentId = 0, lastModified = time, fileHash = null,
        mimeType = null, extension = path.substringAfterLast('.'),
    )

    private fun dir(id: Long, path: String, time: Long) = Resource(
        id = id, name = path.substringAfterLast('/'), path = path, isDirectory = true,
        size = 0, parentId = 0, lastModified = time, fileHash = null,
        mimeType = null, extension = null,
    )
}
