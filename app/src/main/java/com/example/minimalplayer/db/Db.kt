package com.example.minimalplayer.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "playlists", indices = [Index(value = ["url"], unique = true)])
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val title: String,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "channels",
    foreignKeys = [ForeignKey(
        entity = PlaylistEntity::class,
        parentColumns = ["id"],
        childColumns = ["playlistId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["playlistId"]), Index(value = ["isFavorite"])]
)
data class ChannelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val name: String,
    val streamUrl: String,
    val logoUrl: String? = null,
    val groupName: String? = null,
    val tvgId: String? = null,
    val isRadio: Boolean = false,
    val isFavorite: Boolean = false
)

@Entity(
    tableName = "epg_programmes",
    indices = [Index(value = ["channelId", "startEpochMs"]), Index(value = ["endEpochMs"])]
)
data class EpgProgrammeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val channelId: String,
    val title: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val category: String? = null,
    val description: String? = null
)

@Dao
abstract class PlayerDao {
    @Query("SELECT * FROM playlists ORDER BY updatedAtEpochMs DESC")
    abstract fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE url = :url LIMIT 1")
    abstract suspend fun getPlaylistByUrl(url: String): PlaylistEntity?

    // Upsert (а не REPLACE), чтобы не сработал CASCADE и не пропали избранные каналы
    @Upsert
    abstract suspend fun upsertPlaylist(playlist: PlaylistEntity): Long

    @Query("SELECT * FROM playlists")
    abstract suspend fun allPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM channels ORDER BY id ASC")
    abstract suspend fun allChannels(): List<ChannelEntity>

    @Query("DELETE FROM playlists")
    abstract suspend fun clearPlaylists()

    /** Восстановление из копии: заменяем источники и каналы целиком, в одной транзакции. */
    @Transaction
    open suspend fun restoreSources(sources: List<PlaylistEntity>, channels: List<ChannelEntity>) {
        clearPlaylists()
        for (source in sources) {
            // @Upsert при конфликте по уникальному url возвращает -1: берём уже вставленную запись
            val newId = upsertPlaylist(source.copy(id = 0)).let { id ->
                if (id > 0) id else getPlaylistByUrl(source.url)?.id ?: -1L
            }
            if (newId <= 0) continue
            channels.filter { it.playlistId == source.id }.chunked(500).forEach { chunk ->
                insertChannels(chunk.map { it.copy(id = 0, playlistId = newId) })
            }
        }
    }

    @Query("SELECT * FROM channels WHERE playlistId = :playlistId ORDER BY id ASC")
    abstract fun observeChannels(playlistId: Long): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels ORDER BY id ASC")
    abstract fun observeAllChannels(): Flow<List<ChannelEntity>>

    @Query("DELETE FROM playlists WHERE id = :id")
    abstract suspend fun deletePlaylist(id: Long)

    @Query("SELECT streamUrl FROM channels WHERE playlistId = :playlistId AND isFavorite = 1")
    abstract suspend fun favoriteUrls(playlistId: Long): List<String>

    @Query("DELETE FROM channels WHERE playlistId = :playlistId")
    abstract suspend fun deleteChannels(playlistId: Long)

    @Insert
    abstract suspend fun insertChannels(items: List<ChannelEntity>)

    @Query("UPDATE channels SET isFavorite = :fav WHERE id = :id")
    abstract suspend fun setFavorite(id: Long, fav: Boolean)

    @Transaction
    open suspend fun replaceChannels(playlistId: Long, items: List<ChannelEntity>) {
        val favs = favoriteUrls(playlistId).toHashSet()
        deleteChannels(playlistId)
        items.chunked(500).forEach { chunk ->
            insertChannels(chunk.map { it.copy(playlistId = playlistId, isFavorite = it.streamUrl in favs) })
        }
    }

    @Query("SELECT * FROM epg_programmes WHERE endEpochMs >= :minEnd ORDER BY startEpochMs ASC")
    abstract fun observeEpg(minEnd: Long): Flow<List<EpgProgrammeEntity>>

    @Insert
    abstract suspend fun insertEpg(items: List<EpgProgrammeEntity>)

    @Query("DELETE FROM epg_programmes WHERE channelId IN (:ids)")
    abstract suspend fun deleteEpgByChannels(ids: List<String>)

    @Query("DELETE FROM epg_programmes WHERE endEpochMs < :cutoff")
    abstract suspend fun deleteEpgBefore(cutoff: Long): Int

    @Transaction
    open suspend fun replaceEpg(channelIds: List<String>, items: List<EpgProgrammeEntity>, cutoff: Long) {
        channelIds.chunked(500).forEach { deleteEpgByChannels(it) }
        items.chunked(500).forEach { insertEpg(it) }
        deleteEpgBefore(cutoff)
    }
}

@Database(
    entities = [PlaylistEntity::class, ChannelEntity::class, EpgProgrammeEntity::class],
    version = 1,
    exportSchema = false
)
abstract class PlayerDatabase : RoomDatabase() {
    abstract fun dao(): PlayerDao

    companion object {
        @Volatile private var instance: PlayerDatabase? = null

        fun getInstance(context: Context): PlayerDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, PlayerDatabase::class.java, "media_player.db"
            ).fallbackToDestructiveMigration().build().also { instance = it }
        }
    }
}
