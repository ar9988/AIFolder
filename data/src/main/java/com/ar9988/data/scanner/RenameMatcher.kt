package com.ar9988.data.scanner

import com.ar9988.domain.model.Resource

/**
 * 한 폴더 안에서 "사라진 항목" 과 "새로 생긴 항목" 을 짝지어 이름 변경을 찾아낸다.
 *
 * 앱 밖(갤러리, PC 연결 등)에서 이름을 바꾸면 스캐너에는 삭제 하나와 추가 하나로 보인다.
 * 그대로 처리하면 옛 행이 지워지면서 ON DELETE CASCADE 로 태그가, 폴더라면 그 아래 모든
 * 항목과 태그까지 함께 사라진다. 짝을 찾으면 옛 행의 id 를 그대로 살려 경로만 바꾼다.
 *
 * 판정 기준
 * - 파일: 이름을 바꿔도 크기와 수정 시각은 그대로다. 둘이 정확히 같은 후보가 하나뿐일 때만 짝짓는다.
 * - 폴더: DB 가 알던 안쪽 항목 이름의 절반 이상이 새 폴더에도 있으면 같은 폴더로 본다.
 *   둘 다 비어 있으면 수정 시각이 같을 때만 짝짓는다.
 *
 * 틀리게 짝지으면 엉뚱한 파일에 태그가 붙는다. 그래서 애매하면(후보가 둘 이상이거나
 * 점수가 같으면) 짝짓지 않는다. 그 경우는 예전처럼 삭제 + 추가로 처리된다.
 */
internal object RenameMatcher {

    /** 새로 생긴 항목. [childNames] 는 폴더일 때만 쓴다. */
    data class NewEntry(
        val path: String,
        val isDirectory: Boolean,
        val size: Long,
        val lastModified: Long,
        val childNames: Set<String> = emptySet(),
    )

    /** 사라진 항목과, 폴더라면 DB 에 남아 있던 그 안의 항목 이름. */
    data class DeletedEntry(
        val resource: Resource,
        val childNames: Set<String> = emptySet(),
    )

    /** 폴더 안 이름이 이만큼 겹쳐야 같은 폴더로 본다. 겹친 수 ÷ DB 가 알던 항목 수. */
    const val MIN_CHILD_OVERLAP = 0.5

    /** FAT 계열 SD 카드는 시각을 2초 단위로 저장한다. 빈 폴더 비교에만 쓴다. */
    private const val DIRECTORY_MTIME_TOLERANCE_MS = 2_000L

    /** 새 경로 → 이어받을 옛 항목. */
    fun match(
        newEntries: List<NewEntry>,
        deleted: List<DeletedEntry>,
    ): Map<String, Resource> {
        val result = mutableMapOf<String, Resource>()
        result += matchFiles(
            newEntries.filterNot { it.isDirectory },
            deleted.filterNot { it.resource.isDirectory }.map { it.resource }
        )
        result += matchDirectories(
            newEntries.filter { it.isDirectory },
            deleted.filter { it.resource.isDirectory }
        )
        return result
    }

    private fun matchFiles(
        newFiles: List<NewEntry>,
        deletedFiles: List<Resource>,
    ): Map<String, Resource> {
        if (newFiles.isEmpty() || deletedFiles.isEmpty()) return emptyMap()

        // 같은 (크기, 시각) 을 가진 항목이 양쪽에 정확히 하나씩일 때만 확실하다.
        val newByKey = newFiles.groupBy { it.size to it.lastModified }
        val deletedByKey = deletedFiles.groupBy { it.size to it.lastModified }

        return buildMap {
            newByKey.forEach { (key, news) ->
                val olds = deletedByKey[key] ?: return@forEach
                if (news.size == 1 && olds.size == 1) put(news.single().path, olds.single())
            }
        }
    }

    private fun matchDirectories(
        newDirs: List<NewEntry>,
        deletedDirs: List<DeletedEntry>,
    ): Map<String, Resource> {
        if (newDirs.isEmpty() || deletedDirs.isEmpty()) return emptyMap()

        val candidates = buildList {
            for (new in newDirs) {
                for (old in deletedDirs) {
                    val score = directoryScore(new, old)
                    if (score > 0.0) add(Triple(new, old, score))
                }
            }
        }.sortedByDescending { it.third }

        // 점수가 높은 짝부터 확정한다. 한 번 쓴 항목은 다시 쓰지 않는다.
        // 같은 점수로 겨루는 다른 짝이 있으면 그 항목은 아예 짝짓지 않는다.
        val usedNew = mutableSetOf<String>()
        val usedOld = mutableSetOf<Long>()
        val result = mutableMapOf<String, Resource>()

        for ((new, old, score) in candidates) {
            if (new.path in usedNew || old.resource.id in usedOld) continue

            val tied = candidates.any { (otherNew, otherOld, otherScore) ->
                otherScore == score &&
                    (otherNew.path == new.path) != (otherOld.resource.id == old.resource.id) &&
                    otherNew.path !in usedNew &&
                    otherOld.resource.id !in usedOld
            }

            usedNew += new.path
            usedOld += old.resource.id
            if (!tied) result[new.path] = old.resource
        }
        return result
    }

    /** 0 이면 짝이 아니다. */
    private fun directoryScore(new: NewEntry, old: DeletedEntry): Double {
        if (new.childNames.isEmpty() && old.childNames.isEmpty()) {
            val sameTime = kotlin.math.abs(new.lastModified - old.resource.lastModified) <
                DIRECTORY_MTIME_TOLERANCE_MS
            return if (sameTime) 1.0 else 0.0
        }

        if (old.childNames.isEmpty()) return 0.0

        // 분모는 DB 가 알던 항목 수다. 디스크 쪽에는 숨김 파일이나 제외 확장자처럼
        // 색인하지 않는 항목도 들어 있어서, 그쪽으로 나누면 같은 폴더도 점수가 낮게 나온다.
        val overlap = old.childNames.count { it in new.childNames }
        val ratio = overlap.toDouble() / old.childNames.size
        return if (ratio >= MIN_CHILD_OVERLAP) ratio else 0.0
    }
}
