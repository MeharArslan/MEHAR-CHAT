package com.mehar.chat.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "chats", indices = [Index("archived", "lastAt"), Index("peerId")])
data class ChatRow(
    @PrimaryKey val id: String, val peerId: String, val name: String, val lastText: String, val lastAt: Long, val lastMine: Boolean, val lastState: Int?, val lastMessageId: String?,
    val unread: Int, val lastReadSeq: Long, val lastSeq: Long, val clearedSeq: Long, val pinnedAt: Long?, val archived: Boolean, val mutedUntil: Long?, val draft: String, val securityNotice: Boolean, val hold: Boolean,
    val avatar: String?, val blocked: Boolean, val readSent: Long, val markedUnread: Boolean, val hidden: Boolean,
)

/** People in the phone's contact list. [userId] is set when they have an account. */
@Entity(tableName = "contacts", indices = [Index("userId")])
data class ContactRow(@PrimaryKey val phone: String, val name: String, val userId: String?, val avatar: String?)

@Entity(tableName = "messages", indices = [Index("id", unique = true), Index("chatId", "sortKey")])
data class MessageRow(
    /** Numeric key: keeps the search index stable. */
    @PrimaryKey(autoGenerate = true) val row: Long = 0,
    val id: String, val chatId: String, val senderId: String, val mine: Boolean, val seq: Long?, val sortKey: Long, val at: Long, val state: Int, val text: String, val replyTo: String?,
    val files: String, val reactions: String, val edited: Boolean, val deleted: Boolean, val forwarded: Boolean, val unreadable: Boolean,
    val place: String?,
    @ColumnInfo(defaultValue = "0") val played: Boolean = false,
)
/** Voice messages listened to and not yet reported to the server. */
@Entity(tableName = "played") data class PlayedRow(@PrimaryKey val id: String)

@Fts4(contentEntity = MessageRow::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "messages_fts")
data class MessageFts(val text: String)

@Entity(tableName = "seen") data class SeenRow(@PrimaryKey val id: String, val at: Long)
@Entity(tableName = "outbox") data class OutboxRow(@PrimaryKey val id: String, val chatId: String, val kind: String, val targetId: String?, val content: String, val createdAt: Long, val envelopes: String?, val undo: String?)
@Entity(tableName = "devices", indices = [Index("userId")]) class DeviceRow(@PrimaryKey val deviceId: String, val userId: String, val suite: String, val identity: ByteArray, val active: Boolean, val verified: Boolean)
@Entity(tableName = "device_lists") data class DeviceListRow(@PrimaryKey val userId: String)
/** [data] is encrypted with a key held by the Android Keystore. */
@Entity(tableName = "secrets") class SecretRow(@PrimaryKey val name: String, val data: ByteArray)
@Entity(tableName = "numbers") data class NumberRow(@PrimaryKey val name: String, val value: Long)

@Dao
interface ChatDao {
    @Query("SELECT * FROM chats WHERE archived = :archived AND NOT hidden ORDER BY pinnedAt IS NULL, pinnedAt DESC, lastAt DESC") fun watch(archived: Boolean): Flow<List<ChatRow>>
    @Query("SELECT * FROM chats WHERE id = :id") fun watchOne(id: String): Flow<ChatRow?>
    @Query("SELECT * FROM chats WHERE id = :id") suspend fun get(id: String): ChatRow?
    @Query("SELECT * FROM chats") suspend fun all(): List<ChatRow>
    @Upsert suspend fun save(c: ChatRow)
    @Query("UPDATE chats SET draft = :text WHERE id = :id") suspend fun draft(id: String, text: String)
}

/** Paging goes by position in the index (keyset), never by OFFSET, so page 4000 costs the same as page 1. */
@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE chatId = :chat AND sortKey <= :key ORDER BY sortKey DESC LIMIT :n") suspend fun from(chat: String, key: Long, n: Int): List<MessageRow>
    @Query("SELECT * FROM messages WHERE chatId = :chat AND sortKey < :key ORDER BY sortKey DESC LIMIT :n") suspend fun older(chat: String, key: Long, n: Int): List<MessageRow>
    @Query("SELECT * FROM messages WHERE chatId = :chat AND sortKey > :key ORDER BY sortKey ASC LIMIT :n") suspend fun newer(chat: String, key: Long, n: Int): List<MessageRow>
    @Query("SELECT * FROM messages WHERE id = :id") suspend fun get(id: String): MessageRow?
    @Query("SELECT row FROM messages WHERE id = :id") suspend fun rowOf(id: String): Long?
    @Insert suspend fun insert(m: MessageRow)
    @Insert suspend fun insertAll(m: List<MessageRow>)
    @Update suspend fun update(m: MessageRow)
    @Query("SELECT * FROM messages WHERE chatId = :chat AND NOT mine AND NOT deleted AND sortKey > :read AND sortKey < 1125899906842624 ORDER BY sortKey DESC LIMIT :n") suspend fun unread(chat: String, read: Long, n: Int): List<MessageRow>
    @Query("SELECT seq FROM messages WHERE chatId = :chat AND seq IS NOT NULL AND sortKey < 1125899906842624 ORDER BY sortKey DESC LIMIT 1") suspend fun newestSeq(chat: String): Long?
    @Query("SELECT COUNT(*) FROM messages WHERE chatId = :chat AND sortKey > :seq AND sortKey < 1125899906842624 AND NOT mine") suspend fun countAfter(chat: String, seq: Long): Int
    @Query("SELECT * FROM messages WHERE chatId = :chat AND files != '' AND NOT deleted AND sortKey <= :key ORDER BY sortKey DESC LIMIT :n") suspend fun filesBefore(chat: String, key: Long, n: Int): List<MessageRow>
    @Query("SELECT * FROM messages WHERE chatId = :chat AND files != '' AND NOT deleted AND sortKey > :key ORDER BY sortKey LIMIT :n") suspend fun filesAfter(chat: String, key: Long, n: Int): List<MessageRow>
    @Query("SELECT files FROM messages WHERE chatId = :chat AND files != '' AND seq <= :upTo") suspend fun filesUpTo(chat: String, upTo: Long): List<String>
    @Query("SELECT COUNT(*) FROM messages WHERE files LIKE '%' || :id || '%'") suspend fun usesFile(id: String): Int
    @Query("DELETE FROM messages WHERE chatId = :chat AND seq <= :upTo") suspend fun clear(chat: String, upTo: Long)
    @Query("DELETE FROM messages WHERE id = :id") suspend fun deleteForMe(id: String)
    @Query("SELECT m.* FROM messages m JOIN messages_fts f ON m.row = f.rowid WHERE messages_fts MATCH :query AND m.chatId = :chat ORDER BY m.sortKey DESC LIMIT :n") suspend fun searchIn(chat: String, query: String, n: Int): List<MessageRow>
    @Query("SELECT m.* FROM messages m JOIN messages_fts f ON m.row = f.rowid WHERE messages_fts MATCH :query ORDER BY m.row DESC LIMIT :n") suspend fun search(query: String, n: Int): List<MessageRow>
}

@Dao
interface ContactDao {
    @Query("SELECT * FROM contacts ORDER BY name COLLATE NOCASE, phone") fun watch(): Flow<List<ContactRow>>
    @Query("SELECT * FROM contacts WHERE userId IS NOT NULL") fun watchUsers(): Flow<List<ContactRow>>
    @Query("SELECT * FROM contacts") suspend fun all(): List<ContactRow>
    @Query("DELETE FROM contacts") suspend fun clear()
    @Insert suspend fun insert(l: List<ContactRow>)
    @Transaction suspend fun replace(l: List<ContactRow>) { clear(); insert(l) }
}

@Dao
interface StateDao {
    /** This phone got a new identity: sessions made with the old one are useless, and waiting messages must be encrypted again. */
    @Query("DELETE FROM secrets WHERE name LIKE 'session:%'") suspend fun forgetSessions()
    @Query("UPDATE outbox SET envelopes = NULL") suspend fun forgetEnvelopes()
    @Query("DELETE FROM device_lists") suspend fun forgetDeviceLists()
    @Query("SELECT EXISTS(SELECT 1 FROM seen WHERE id = :id)") suspend fun seen(id: String): Boolean
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun markSeen(s: SeenRow)
    @Query("DELETE FROM seen WHERE at < :before") suspend fun forgetSeen(before: Long)
    @Query("SELECT id FROM played LIMIT 200") suspend fun played(): List<String>
    @Upsert suspend fun addPlayed(p: PlayedRow)
    @Query("DELETE FROM played WHERE id IN (:ids)") suspend fun removePlayed(ids: List<String>)
    @Query("SELECT * FROM outbox ORDER BY createdAt") suspend fun outbox(): List<OutboxRow>
    @Upsert suspend fun saveOutbox(o: OutboxRow)
    @Query("DELETE FROM outbox WHERE id = :id") suspend fun removeOutbox(id: String)
    @Query("SELECT EXISTS(SELECT 1 FROM device_lists WHERE userId = :user)") suspend fun deviceListFresh(user: String): Boolean
    @Query("SELECT * FROM devices WHERE userId = :user") suspend fun devices(user: String): List<DeviceRow>
    @Query("UPDATE devices SET active = 0 WHERE userId = :user") suspend fun deactivate(user: String)
    @Query("UPDATE devices SET verified = :yes WHERE deviceId = :id") suspend fun verified(id: String, yes: Boolean)
    @Upsert suspend fun saveDevices(d: List<DeviceRow>)
    @Upsert suspend fun markFresh(d: DeviceListRow)
    @Query("DELETE FROM device_lists WHERE userId = :user") suspend fun markStale(user: String)
    @Query("SELECT data FROM secrets WHERE name = :name") suspend fun secret(name: String): ByteArray?
    @Upsert suspend fun saveSecret(s: SecretRow)
    @Query("SELECT value FROM numbers WHERE name = :name") suspend fun number(name: String): Long?
    @Upsert suspend fun saveNumber(n: NumberRow)
}

@Database(
    entities = [ChatRow::class, MessageRow::class, MessageFts::class, SeenRow::class, OutboxRow::class, DeviceRow::class, DeviceListRow::class, SecretRow::class, NumberRow::class, ContactRow::class, PlayedRow::class],
    version = 4, exportSchema = true,
)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chats(): ChatDao
    abstract fun messages(): MessageDao
    abstract fun state(): StateDao
    abstract fun contacts(): ContactDao
    companion object {
        val FROM_3 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN played INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS `played` (`id` TEXT NOT NULL, PRIMARY KEY(`id`))")
            }
        }
        val FROM_2 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chats ADD COLUMN readSent INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE chats ADD COLUMN markedUnread INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE chats ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN place TEXT")
            }
        }
        val FROM_1 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chats ADD COLUMN avatar TEXT")
                db.execSQL("ALTER TABLE chats ADD COLUMN blocked INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS `contacts` (`phone` TEXT NOT NULL, `name` TEXT NOT NULL, `userId` TEXT, `avatar` TEXT, PRIMARY KEY(`phone`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_contacts_userId` ON `contacts` (`userId`)")
            }
        }
    }
}
