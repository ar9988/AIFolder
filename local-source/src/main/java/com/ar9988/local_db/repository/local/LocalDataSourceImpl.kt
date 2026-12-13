package com.ar9988.local_db.repository.local

import com.ar9988.domain.model.FileNameRow
import androidx.room.withTransaction
import com.ar9988.data.repository.local.LocalDataSource
import com.ar9988.domain.model.CategoryTagGroupModel
import com.ar9988.domain.model.DateRange
import com.ar9988.domain.model.Resource
import com.ar9988.domain.model.ResourceTagCrossRefModel
import com.ar9988.domain.model.Tag
import com.ar9988.domain.model.TagWithCount
import com.ar9988.local_db.dao.ResourceDao
import com.ar9988.local_db.dao.TagDao
import com.ar9988.local_db.db.AppDatabase
import com.ar9988.local_db.entity.ResourceEntity
import com.ar9988.local_db.entity.ResourceTagCrossRef
import com.ar9988.local_db.mapper.toDomain
import com.ar9988.local_db.mapper.toEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.collections.map

class LocalDataSourceImpl(
    private val resourceDao: ResourceDao,
    private val tagDao: TagDao,
    private val appDatabase: AppDatabase,
) : LocalDataSource {
    override suspend fun getResourceById(id: Long): Resource? {
        val entity = resourceDao.getResourceById(id)
        return entity?.toDomain()
    }

    override suspend fun getTagName(tagId: Long): String {
        return tagDao.getTag(tagId).tagName
    }

    override suspend fun renameResource(id: Long, newName: String, newPath: String) {
        resourceDao.renameResource(id,newName,newPath)
    }

    override suspend fun updateResource(resource: Resource) {
        resourceDao.updateResource(resource.toEntity())
    }

    override suspend fun getResourceByPath(path: String): Resource? {
        return resourceDao.getResourceByPath(path)?.toDomain()
    }

    override fun getResourcesInFolder(parentId: Long?): Flow<List<Resource>> {
        return resourceDao.getResourcesInFolder(parentId).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override suspend fun getAllDirectories(): List<Resource> {
        return resourceDao.getAllDirectories().map { it.toDomain() }
    }

    override suspend fun getAllFileNames(): List<FileNameRow> {
        return resourceDao.getAllFileNames().map { FileNameRow(it.id, it.name) }
    }

    override suspend fun getResourcesInFolderOnce(parentId: Long?): List<Resource> {
        return resourceDao.getResourcesInFolderOnce(parentId).map { it ->
            it.toDomain()
        }
    }

    override fun getResourcesByTag(tagId: Long): Flow<List<Resource>> {
        return resourceDao.getResourcesByTag(tagId).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override fun getResourcesByMimeType(pattern: String) :Flow<List<Resource>> {
        return resourceDao.getResourcesByMimeType(pattern).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override fun getResourcesByExtensions(extensions: List<String>)  :Flow<List<Resource>> {
        return resourceDao.getResourcesByExtensions(extensions).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    /**
     * 넣되, 같은 경로가 이미 있으면 그 행을 제자리에서 갱신하고 기존 id 를 돌려준다.
     *
     * 기존 행을 지우고 새로 넣으면(REPLACE) CASCADE 로 하위 항목과 태그가 사라진다.
     * 스캔 중에 앱에서 폴더를 만들었거나, 취소된 스캔이 남긴 캐시로 같은 경로를 다시
     * 넣는 경우에 실제로 일어나던 일이다.
     */
    override suspend fun insertResource(resource: Resource) : Long {
        return appDatabase.withTransaction {
            insertOrUpdateByPath(resource.toEntity())
        }
    }

    private suspend fun insertOrUpdateByPath(entity: ResourceEntity): Long {
        val insertedId = resourceDao.insertResource(entity)
        if (insertedId != -1L) return insertedId
        return updateConflicting(entity)
    }

    private suspend fun updateConflicting(entity: ResourceEntity): Long {
        val existingId = resourceDao.getResourceByPath(entity.path)?.id
            ?: entity.id.takeIf { it != 0L }
            ?: error("insert 가 충돌했는데 기존 행을 찾지 못했다: ${entity.path}")
        resourceDao.updateResource(entity.copy(id = existingId))
        return existingId
    }

    override suspend fun addTagToResource(resourceId: Long, tagId: Long) {
        resourceDao.addTagToResource(ResourceTagCrossRef(resourceId, tagId))
    }

    override suspend fun insertAll(resources: List<Resource>) {
        if (resources.isEmpty()) return
        appDatabase.withTransaction {
            val entities = resources.map { it.toEntity() }
            val ids = resourceDao.insertAll(entities)
            ids.forEachIndexed { index, id ->
                if (id == -1L) updateConflicting(entities[index])
            }
        }
    }

    override suspend fun deleteAll(resources: List<Resource>) {
        if(resources.isEmpty()) return
        resourceDao.deleteAll(resources.map { it.toEntity() })
    }

    override suspend fun deleteAllByIds(resources: List<Long>) {
        if(resources.isEmpty()) return
        resourceDao.deleteAllByIds(resources)
    }

    override suspend fun deleteResource(resource: Resource) {
        val entity = resource.toEntity()
        resourceDao.deleteResource(entity)
    }

    override suspend fun deleteByFolderPath(path: String) {
        resourceDao.deleteByPath(path)
    }

    override suspend fun updateAll(updated: List<Resource>) {
        if (updated.isEmpty()) return
        updated.chunked(900).forEach { chunk ->
            resourceDao.updateResources(chunk.map { it.toEntity() })
        }
    }

    override fun getTagsWithCount(): Flow<List<TagWithCount>> {
        return tagDao.getTagsWithCount()
    }

    override suspend fun updateAllByIds(updated: List<Triple<Long,String,Long?>>) {
        // id, path, parentId
        if (updated.isEmpty()) return
        updated.chunked(900).forEach { chunk ->
            chunk.forEach { (id, path, parentId) ->
                resourceDao.updatePathAndParent(id, path, parentId)
            }
        }
    }

    override suspend fun updateSubtreePath(oldPath: String, newPath: String) {
        resourceDao.updateSubtreePath(oldPath,newPath)
    }

    override fun getResourcesByQuery(query: String): Flow<List<Resource>> {
        return resourceDao.getResourcesByQuery(query).map { entities ->
            entities.map{it.toDomain()}
        }
    }

    override fun getResourcesByTagsAndQuery(
        query: String,
        tagIds: List<Long>
    ): Flow<List<Resource>> {
        return resourceDao.getResourcesByTagsAndQuery(query,tagIds).map { entities ->
            entities.map{it.toDomain()}
        }
    }


    override fun getResourcesByTags(selectedTags: List<Long>): Flow<List<Resource>> {
        return resourceDao.getResourcesByTags(selectedTags,selectedTags.size).map { entities ->
            entities.map{it.toDomain()}
        }
    }

    override suspend fun insertTag(tag: Tag): Tag {
        val id = tagDao.insertTag(tag.toEntity())
        return tagDao.getTag(id).toDomain()
    }

    override fun getAllTags(): Flow<List<Tag>> {
        return tagDao.getAllTags().map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override suspend fun insertResourceTagCrossRefs(
        resourceIds: List<Long>,
        tagId: Long,
    ) {
        appDatabase.withTransaction {
            val refs = resourceIds.map { resId ->
                ResourceTagCrossRefModel(resourceId = resId, tagId = tagId)
            }
            resourceDao.addTagToResourceAll(refs.map { it.toEntity() })
            tagDao.updateLastUsedAt(tagId, System.currentTimeMillis())
        }
    }

    override suspend fun deleteResourceTagCrossRefs(refs: List<ResourceTagCrossRefModel>) {
        resourceDao.deleteResourceTagCrossRef(refs.map { it.toEntity() })
    }

    override fun deleteTag(tagId: Long): Int {
        return tagDao.deleteTag(tagId)
    }

    override fun updateTag(tag: Tag): Int {
        return tagDao.updateTag(tag.toEntity())
    }

    override suspend fun searchByTagsAndDate(
        tagIds: List<Long>,
        dateRange: DateRange?,
    ): List<Resource> {
        return resourceDao.searchByTagsAndDate(
            tagIds = tagIds,
            startDate = dateRange?.start,
            endDate = dateRange?.end,
        ).map { it.toDomain() }
    }

    override suspend fun searchByDateAndKeyword(
        dateRange: DateRange?,
    ): List<Resource> {
        return resourceDao.searchByDateAndKeyword(
            startDate = dateRange?.start,
            endDate = dateRange?.end,
        ).map { it.toDomain() }
    }

    override suspend fun getTag(tagId: Long) : Tag{
        return tagDao.getTag(tagId).toDomain()
    }

    override fun deleteTags(tagIds: List<Long>) {
        tagDao.deleteTags(tagIds)
    }

    override fun getTagGroupsByCategory(mimePattern: String): Flow<List<CategoryTagGroupModel>> {
        return resourceDao.getTagGroupsByCategory(mimePattern)
    }

    override fun getTagGroupsByExtensions(extensions: List<String>): Flow<List<CategoryTagGroupModel>> {
        return resourceDao.getTagGroupsByExtensions(extensions)
    }
}
