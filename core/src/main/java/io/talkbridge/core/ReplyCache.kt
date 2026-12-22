package io.talkbridge.core

/**
 * 방마다 가장 최근의 알림 답장 세션을 메모리에 기억한다. [T] 는 플랫폼의 답장 액션.
 * 보낸 뒤에도 지우지 않아 이어서 답장할 수 있다. 새 알림이 오면 교체하고, [ttlMs] 가 지나거나 앱이 세션을 닫으면 쓰지 않는다.
 */
class ReplyCache<T : Any>(
    private val now: () -> Long,
    private val ttlMs: Long = TTL_MS,
    private val capacity: Int = 100
) {
    private class Entry<T>(val name: String, val session: T, val at: Long, var closed: Boolean = false)

    sealed class Lookup<out T> {
        class Found<T>(val session: T) : Lookup<T>()
        object Missing : Lookup<Nothing>()
        object Expired : Lookup<Nothing>()
        /** 카톡이 세션을 닫았다. 새 알림이 와야 다시 쓸 수 있다. */
        object Closed : Lookup<Nothing>()
    }

    private val entries = object : LinkedHashMap<String, Entry<T>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Entry<T>>) = size > capacity
    }

    @Synchronized fun put(room: String, name: String, session: T) { entries[room] = Entry(name, session, now()) }

    @Synchronized fun find(room: String): Lookup<T> {
        val e = entries[room] ?: return Lookup.Missing
        return when {
            e.closed -> Lookup.Closed
            now() - e.at !in 0..ttlMs -> Lookup.Expired
            else -> Lookup.Found(e.session)
        }
    }

    /** 발송이 거절된 세션. 그 사이 새 알림으로 교체됐으면 건드리지 않는다. */
    @Synchronized fun close(room: String, session: T) { entries[room]?.let { if (it.session === session) it.closed = true } }

    /** 이름이 정확히 같은 방이 하나뿐일 때만 그 방의 키. 같은 이름이 둘 이상이면 어느 방인지 모르므로 null. */
    @Synchronized fun roomNamed(name: String): String? =
        entries.entries.filter { RoomName.same(it.value.name, name) }.map { it.key }.singleOrNull()

    companion object { const val TTL_MS = 24 * 3_600_000L }
}
