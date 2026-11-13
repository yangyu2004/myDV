package com.github.mytv.dv.domain.pagination

class Page<T>(
    val items: List<T>,
    nextCursor: Long,
    val hasMore: Boolean,
) {
    val nextCursor: Long = if (!hasMore && nextCursor < 0L) 0L else nextCursor

    init {
        require(this.nextCursor >= 0L)
    }

    operator fun component1(): List<T> = items
    operator fun component2(): Long = nextCursor
    operator fun component3(): Boolean = hasMore

    fun copy(
        items: List<T> = this.items,
        nextCursor: Long = this.nextCursor,
        hasMore: Boolean = this.hasMore,
    ): Page<T> = Page(items, nextCursor, hasMore)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Page<*>) return false
        return items == other.items && nextCursor == other.nextCursor && hasMore == other.hasMore
    }

    override fun hashCode(): Int {
        var result = items.hashCode()
        result = 31 * result + nextCursor.hashCode()
        result = 31 * result + hasMore.hashCode()
        return result
    }

    override fun toString(): String =
        "Page(items=$items, nextCursor=$nextCursor, hasMore=$hasMore)"
}
