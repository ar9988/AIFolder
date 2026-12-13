package com.ar9988.local_db.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.ar9988.domain.model.CategoryTagGroupModel
import com.ar9988.local_db.entity.ResourceEntity
import com.ar9988.local_db.entity.ResourceTagCrossRef
import com.ar9988.local_db.entity.ResourceWithTags
import com.ar9988.local_db.entity.FileNameProjection
import kotlinx.coroutines.flow.Flow

@Dao
interface ResourceDao {
    // 1. 특정 폴더 내의 파일/폴더 목록 (태그 포함) 가져오기
    @Transaction
    @Query("""
    SELECT * FROM resource 
    WHERE (:parentId IS NULL AND parentId IS NULL) 
       OR (parentId = :parentId)
""")
    fun getResourcesInFolder(parentId: Long?): Flow<List<ResourceWithTags>>
    @Transaction
    @Query("SELECT * FROM resource WHERE parentId = :parentId")
    fun getResourcesInFolderOnce(parentId: Long?): List<ResourceEntity>

    /**
     * 폴더 트리 전체.
     *
     * 목록 읽기를 건너뛴 폴더에서도 하위 폴더로는 계속 내려가야 하는데,
     * 그때마다 조회하면 폴더 수만큼 왕복이 생긴다. 한 번에 받아 메모리에서 훑는다.
     * 파일은 제외하므로 수천 행 수준이다.
     */
    @Query("SELECT * FROM resource WHERE isDirectory = 1")
    suspend fun getAllDirectories(): List<ResourceEntity>

    /**
     * 시작 태그 제안용. 이름만 필요하므로 태그까지 딸려오는 조회를 쓰지 않는다.
     * 라이브러리 전체를 훑기 때문에 컬럼 두 개로 줄이는 차이가 크다.
     */
    @Query("SELECT id, name FROM resource WHERE isDirectory = 0")
    suspend fun getAllFileNames(): List<FileNameProjection>

    // 2. 특정 태그가 달린 모든 리소스 검색
    @Transaction
    @Query("""
    SELECT resource.*
    FROM resource 
    INNER JOIN resource_tag_cross_ref 
    ON resource.id = resource_tag_cross_ref.resourceId 
    WHERE resource_tag_cross_ref.tagId = :tagId
""")
    fun getResourcesByTag(tagId: Long): Flow<List<ResourceWithTags>>

    // 3. 리소스 삽입 및 업데이트
    //
    // REPLACE 를 쓰면 안 된다. SQLite 의 REPLACE 는 충돌한 행을 지우고 새로 넣는데,
    // 그 삭제에 ON DELETE CASCADE 가 걸려 하위 리소스와 태그 연결까지 함께 지워진다.
    // 충돌하면 -1 을 돌려주고, 기존 행 갱신은 LocalDataSourceImpl 이 맡는다.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertResource(resource: ResourceEntity):Long

    // 4. 태그 연결 추가
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTagToResource(crossRef: ResourceTagCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTagToResourceAll(crossRefs: List<ResourceTagCrossRef>)

    /** [insertResource] 와 같은 이유로 IGNORE. 충돌한 항목은 -1 로 돌아온다. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(resources: List<ResourceEntity>): List<Long>

    @Delete
    suspend fun deleteResourceTagCrossRef(refs:List<ResourceTagCrossRef>)

    @Delete
    suspend fun deleteAll(entities: List<ResourceEntity>)

    @Query("DELETE FROM resource WHERE id IN (:ids)")
    suspend fun deleteAllByIds(ids: List<Long>)

    // LIKE 를 쓰면 안 된다. 경로의 '_' 와 '%' 가 와일드카드가 되어 my_docs 가 myXdocs 까지
    // 잡고, 대소문자도 무시한다. 접두사를 글자 그대로 비교한다.
    @Query("""
    DELETE FROM resource
    WHERE path = :folderPath
    OR SUBSTR(path, 1, LENGTH(:folderPath) + 1) = :folderPath || '/'
""")
    suspend fun deleteByPath(folderPath: String)

    @Delete
    suspend fun deleteResource(entity: ResourceEntity)

    @Update
    suspend fun updateResources(resources: List<ResourceEntity>)

    @Query("""
    UPDATE resource 
    SET path = :path, parentId = :parentId 
    WHERE id = :id
""")
    suspend fun updatePathAndParent(
        id: Long,
        path: String,
        parentId: Long?
    )

    @Update
    suspend fun updateResource(resources: ResourceEntity)

    @Query("""
        UPDATE resource 
        SET path = :newPath || SUBSTR(path, LENGTH(:oldPath) + 1) 
        WHERE SUBSTR(path, 1, LENGTH(:oldPath) + 1) = :oldPath || '/'
    """)
    suspend fun updateSubtreePath(oldPath: String, newPath: String)

    @Query("SELECT * FROM resource WHERE path = :path LIMIT 1")
    suspend fun getResourceByPath(path: String): ResourceEntity?

    @Transaction
    @Query("""
        SELECT * FROM resource 
        WHERE isDirectory = 0 AND mimeType LIKE :mimePattern
    """)
    fun getResourcesByMimeType(mimePattern: String): Flow<List<ResourceWithTags>>

    @Transaction
    @Query("""
        SELECT * FROM resource 
        WHERE isDirectory = 0 AND extension IN (:extensions)
    """)
    fun getResourcesByExtensions(extensions: List<String>): Flow<List<ResourceWithTags>>

    @Transaction
    @Query("""
        SELECT * FROM resource 
        WHERE id IN (
            SELECT resourceId
            FROM resource_tag_cross_ref 
            WHERE tagId IN (:tagIds)
            GROUP BY resourceId
            HAVING COUNT(DISTINCT tagId) = :tagCount
        )
        AND (:query == '' OR name LIKE '%' || :query || '%')
    """)
    fun getResourcesByTagsAndQuery(query: String, tagIds: List<Long>, tagCount: Int = tagIds.size): Flow<List<ResourceWithTags>>

    @Transaction
    @Query("""
    SELECT * FROM resource
    WHERE name LIKE '%' || :query || '%'
       OR extension LIKE '%' || :query || '%'
""")
    fun getResourcesByQuery(query: String): Flow<List<ResourceWithTags>>

    @Query("UPDATE resource SET path = :newPath, name = :newName WHERE id == :id")
    suspend fun renameResource(id: Long, newName: String, newPath: String)

    @Transaction
    @Query("""
        SELECT * FROM resource 
        WHERE id IN (
            SELECT resourceId
            FROM resource_tag_cross_ref 
            WHERE tagId IN (:selectedTags)
            GROUP BY resourceId
            HAVING COUNT(DISTINCT tagId) = :tagCount
        )
    """)
    fun getResourcesByTags(selectedTags: List<Long>, tagCount: Int): Flow<List<ResourceWithTags>>

    @Transaction
    @Query("""
SELECT DISTINCT r.*
FROM resource r
JOIN resource_tag_cross_ref rt
ON r.id = rt.resourceId
WHERE rt.tagId IN (:tagIds)
AND (:startDate IS NULL OR r.lastModified >= :startDate)
AND (:endDate IS NULL OR r.lastModified <= :endDate)
ORDER BY r.lastModified DESC
""")
    suspend fun searchByTagsAndDate(
        tagIds: List<Long>,
        startDate: Long?,
        endDate: Long?,
    ): List<ResourceWithTags>

    @Transaction
    @Query("""
SELECT *
FROM resource
WHERE (:startDate IS NULL OR lastModified >= :startDate)
AND (:endDate IS NULL OR lastModified <= :endDate)
ORDER BY lastModified DESC
""")
    suspend fun searchByDateAndKeyword(
        startDate: Long?,
        endDate: Long?,
    ): List<ResourceWithTags>

    @Query("SELECT * FROM resource WHERE id = :resId LIMIT 1")
    suspend fun getResourceById(resId: Long): ResourceEntity?

    @Query("""
    SELECT DISTINCT r.* FROM resource r
    INNER JOIN resource_tag_cross_ref rt ON r.id = rt.resourceId
    WHERE rt.tagId = :tagId
    AND r.mimeType LIKE :mimePattern
    ORDER BY r.lastModified DESC
""")
    @Transaction
    fun getPagedResourcesByTag(
        tagId: Long,
        mimePattern: String
    ): PagingSource<Int, ResourceWithTags>

    @Transaction
    @Query("""
    SELECT DISTINCT r.* FROM resource r
    INNER JOIN resource_tag_cross_ref rt ON r.id = rt.resourceId
    WHERE rt.tagId = :tagId
    AND r.extension IN (:extensions)
    ORDER BY r.lastModified DESC
    """)
    fun getPagedResourcesByTag(
        tagId: Long,
        extensions: List<String>
    ): PagingSource<Int,ResourceWithTags>
    @Query("""
    SELECT r.* FROM resource r
    WHERE r.mimeType LIKE :mimePattern
    AND NOT EXISTS (
        SELECT 1 FROM resource_tag_cross_ref rt 
        WHERE rt.resourceId = r.id
    )
    ORDER BY r.lastModified DESC
""")
    @Transaction
    fun getPagedUntaggedResources(
        mimePattern: String
    ): PagingSource<Int, ResourceWithTags>

    @Query("""
    SELECT r.* FROM resource r
    WHERE r.extension IN (:extensions)
    AND NOT EXISTS (
        SELECT 1 FROM resource_tag_cross_ref rt 
        WHERE rt.resourceId = r.id
    )
    ORDER BY r.lastModified DESC
""")
    @Transaction
    fun getPagedUntaggedResources(
        extensions: List<String>
    ): PagingSource<Int, ResourceWithTags>

    @Query("""
    SELECT * FROM (
    SELECT 
        t.tagId AS tagId, 
        t.tagName AS tagName, 
        t.tagColor AS tagColor, 
        COUNT(rt.resourceId) AS fileCount,
        (SELECT r.path FROM resource r 
         JOIN resource_tag_cross_ref rtc ON r.id = rtc.resourceId 
         WHERE rtc.tagId = t.tagId 
         AND r.mimeType LIKE :mimePattern
         ORDER BY r.lastModified DESC
         LIMIT 1) AS thumbnailPath
    FROM tags t
    JOIN resource_tag_cross_ref rt ON t.tagId = rt.tagId
    JOIN resource r ON rt.resourceId = r.id
    WHERE r.isDirectory = 0 AND r.mimeType LIKE :mimePattern
    GROUP BY t.tagId

    UNION ALL

    SELECT 
        -1 AS tagId, 
        '태그 없음' AS tagName, 
        :defaultColor AS tagColor,
        COUNT(*) AS fileCount,
        (SELECT path FROM resource 
         WHERE id NOT IN (SELECT resourceId FROM resource_tag_cross_ref)
         AND isDirectory = 0 
         AND mimeType LIKE :mimePattern
         ORDER BY lastModified DESC
         LIMIT 1) AS thumbnailPath
    FROM resource
    WHERE id NOT IN (SELECT resourceId FROM resource_tag_cross_ref)
      AND isDirectory = 0 
      AND mimeType LIKE :mimePattern
) AS combined_results
WHERE fileCount > 0
ORDER BY fileCount DESC
""")
    fun getTagGroupsByCategory(mimePattern: String,defaultColor: Long = 0xFF888888L): Flow<List<CategoryTagGroupModel>>

    @Query("""
    SELECT * FROM (
        SELECT 
            t.tagId AS tagId, 
            t.tagName AS tagName, 
            t.tagColor AS tagColor, 
            COUNT(rt.resourceId) AS fileCount,
            (SELECT r.path FROM resource r 
             JOIN resource_tag_cross_ref rtc ON r.id = rtc.resourceId 
             WHERE rtc.tagId = t.tagId 
             AND r.extension IN (:extensions)
             ORDER BY r.lastModified DESC
             LIMIT 1) AS thumbnailPath
        FROM tags t
        JOIN resource_tag_cross_ref rt ON t.tagId = rt.tagId
        JOIN resource r ON rt.resourceId = r.id
        WHERE r.isDirectory = 0 AND r.extension IN (:extensions)
        GROUP BY t.tagId

        UNION ALL

        SELECT 
            -1 AS tagId, 
            '태그 없음' AS tagName, 
            :defaultColor AS tagColor,
            COUNT(*) AS fileCount,
            (SELECT path FROM resource 
             WHERE id NOT IN (SELECT resourceId FROM resource_tag_cross_ref)
             AND isDirectory = 0 
             AND extension IN (:extensions)
             ORDER BY lastModified DESC
             LIMIT 1) AS thumbnailPath
        FROM resource
        WHERE id NOT IN (SELECT resourceId FROM resource_tag_cross_ref)
          AND isDirectory = 0 
          AND extension IN (:extensions)
    ) combined_results
    WHERE fileCount > 0
    ORDER BY fileCount DESC
""")
    fun getTagGroupsByExtensions(extensions: List<String>,defaultColor: Long = 0xFF888888L): Flow<List<CategoryTagGroupModel>>
}