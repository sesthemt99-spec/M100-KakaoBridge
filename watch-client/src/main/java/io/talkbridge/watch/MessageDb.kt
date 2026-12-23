package io.talkbridge.watch

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.talkbridge.core.ChatMessage
import io.talkbridge.core.RoomName

class Conversation(val room: String, val name: String, val lastText: String, val lastTs: Long, val unread: Int, val avatar: String)

/** status: 0 받은 메시지, 1 보내는 중, 2 보냄, 3 실패 */
class Bubble(val id: String, val sender: String, val text: String, val ts: Long, val status: Int, val error: String) {
    val slot get() = if (status == 0) 0 else sender.removePrefix("slot:").toIntOrNull() ?: 0
}

/** 저장량에 상한을 둔 작은 DB (방 30개 × 메시지 60개). */
class MessageDb(context: Context) : SQLiteOpenHelper(context, "talk.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE conv(room TEXT PRIMARY KEY, name TEXT, last TEXT, ts INTEGER, unread INTEGER, grp INTEGER, avatar TEXT)")
        db.execSQL("CREATE TABLE msg(id TEXT PRIMARY KEY, room TEXT, sender TEXT, body TEXT, ts INTEGER, status INTEGER, error TEXT)")
        db.execSQL("CREATE INDEX msg_room ON msg(room, ts)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) db.execSQL("ALTER TABLE conv ADD COLUMN avatar TEXT")
    }

    private inline fun <T> tx(block: (SQLiteDatabase) -> T): T = writableDatabase.let { db ->
        db.beginTransaction()
        try { block(db).also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    /** 새 메시지면 true. 이미 있으면 아무것도 바꾸지 않는다. */
    fun insertIncoming(m: ChatMessage, read: Boolean): Boolean = tx { db ->
        val v = ContentValues().apply {
            put("id", m.id); put("room", m.room); put("sender", m.sender); put("body", m.text)
            put("ts", m.ts); put("status", 0); put("error", "")
        }
        if (db.insertWithOnConflict("msg", null, v, SQLiteDatabase.CONFLICT_IGNORE) == -1L) return@tx false
        val last = if (m.group) "${m.sender}: ${m.text}" else m.text
        touch(db, m.room, m.roomName, last, m.ts, m.group)
        if (m.avatar.isNotEmpty()) db.execSQL("UPDATE conv SET avatar=? WHERE room=? AND ts<=?", arrayOf<Any>(m.avatar, m.room, m.ts))
        if (!read) db.execSQL("UPDATE conv SET unread=unread+1 WHERE room=?", arrayOf(m.room))
        trim(db, m.room)
        true
    }

    class Sent(val room: String, val name: String, val text: String, val slot: Int)

    /** 보낸 메시지와 그 대화의 이름. */
    fun sent(rid: String): Sent? =
        readableDatabase.rawQuery("SELECT m.room, c.name, m.body, m.status, m.sender FROM msg m JOIN conv c ON c.room=m.room WHERE m.id=? AND m.status<>0", arrayOf(rid))
            .map { Sent(it.getString(0), it.getString(1), it.getString(2), Bubble("", it.getString(4), "", 0, it.getInt(3), "").slot) }.firstOrNull()

    /** 같은 말풍선을 선톡 경로로 다시 보낸다. 휴대폰은 rid 별로 결과를 기억하므로 새 rid 를 쓴다. */
    fun retryAsSlot(rid: String, newRid: String, slot: Int) =
        writableDatabase.execSQL("UPDATE msg SET id=?, sender=?, status=1, error='' WHERE id=?", arrayOf<Any>(newRid, "slot:$slot", rid))

    /** 이름(인원수 제외)이 같은 대화가 하나뿐이면 그 방, 아니면 null. 선톡을 기존 대화에 이어 보여 주는 데만 쓴다. */
    fun roomNamed(name: String): String? = conversations()
        .filter { RoomName.key(RoomName.normalizeRoomTitle(it.name)) == RoomName.key(RoomName.normalizeRoomTitle(name)) }.map { it.room }.singleOrNull()

    fun ensureConversation(room: String, name: String) =
        writableDatabase.execSQL("INSERT OR IGNORE INTO conv(room,name,last,ts,unread,grp) VALUES(?,?,'',0,0,0)", arrayOf(room, name))

    /** [slot] 이 0이 아니면 고정 방 선톡. 보낸 사람 칸에 "slot:번호"로 적어 다시 보낼 때 같은 경로를 쓴다. */
    fun insertOutgoing(rid: String, room: String, text: String, ts: Long, slot: Int = 0) = tx { db ->
        db.insert("msg", null, ContentValues().apply {
            put("id", rid); put("room", room); put("sender", if (slot == 0) "" else "slot:$slot"); put("body", text); put("ts", ts); put("status", 1); put("error", "")
        })
        db.execSQL("UPDATE conv SET last=?, ts=? WHERE room=?", arrayOf<Any>(text, ts, room))
        trim(db, room)
    }

    fun setResult(rid: String, error: String?) {
        writableDatabase.execSQL("UPDATE msg SET status=?, error=? WHERE id=?", arrayOf<Any>(if (error == null) 2 else 3, error ?: "", rid))
    }

    /** 앱이 죽기 전에 결과를 못 받은 답장은 다시 보내지 않고 실패로 표시한다(이중 발송 방지). */
    fun failStale(error: String) {
        writableDatabase.execSQL("UPDATE msg SET status=3, error=? WHERE status=1", arrayOf<Any>(error))
    }

    fun delete(id: String) { writableDatabase.delete("msg", "id=?", arrayOf(id)) }
    fun markRead(room: String) = writableDatabase.execSQL("UPDATE conv SET unread=0 WHERE room=?", arrayOf(room))
    fun clear() = tx { it.delete("msg", null, null); it.delete("conv", null, null); Unit }

    private fun touch(db: SQLiteDatabase, room: String, name: String, last: String, ts: Long, group: Boolean) {
        db.execSQL("INSERT OR IGNORE INTO conv(room,name,last,ts,unread,grp) VALUES(?,?,?,?,0,?)", arrayOf<Any>(room, name, last, 0, if (group) 1 else 0))
        db.execSQL("UPDATE conv SET name=?, last=?, ts=? WHERE room=? AND ts<=?", arrayOf<Any>(name, last, ts, room, ts))
    }

    private fun trim(db: SQLiteDatabase, room: String) {
        db.execSQL("DELETE FROM msg WHERE room=? AND id NOT IN (SELECT id FROM msg WHERE room=? ORDER BY ts DESC, rowid DESC LIMIT $PER_ROOM)", arrayOf(room, room))
        db.execSQL("DELETE FROM conv WHERE room NOT IN (SELECT room FROM conv ORDER BY ts DESC LIMIT $ROOMS)")
        db.execSQL("DELETE FROM msg WHERE room NOT IN (SELECT room FROM conv)")
    }

    fun conversations(): List<Conversation> =
        readableDatabase.rawQuery("SELECT room,name,last,ts,unread,avatar FROM conv ORDER BY ts DESC", null)
            .map { Conversation(it.getString(0), it.getString(1), it.getString(2), it.getLong(3), it.getInt(4), it.getString(5).orEmpty()) }

    fun messages(room: String): List<Bubble> =
        readableDatabase.rawQuery("SELECT id,sender,body,ts,status,error FROM msg WHERE room=? ORDER BY ts, rowid", arrayOf(room))
            .map { Bubble(it.getString(0), it.getString(1), it.getString(2), it.getLong(3), it.getInt(4), it.getString(5)) }

    fun roomName(room: String): String? =
        readableDatabase.rawQuery("SELECT name FROM conv WHERE room=?", arrayOf(room)).map { it.getString(0) }.firstOrNull()

    private inline fun <T> Cursor.map(f: (Cursor) -> T): List<T> = use { c ->
        ArrayList<T>(c.count).apply { while (c.moveToNext()) add(f(c)) }
    }

    companion object { const val ROOMS = 30; const val PER_ROOM = 60 }
}
