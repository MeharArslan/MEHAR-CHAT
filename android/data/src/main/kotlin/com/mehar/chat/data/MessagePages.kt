package com.mehar.chat.data

import androidx.paging.PagingSource
import androidx.paging.PagingState

/** Newest first. Keys are sort positions. */
class MessagePages(private val dao: MessageDao, private val chatId: String) : PagingSource<Long, MessageRow>() {
    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, MessageRow> {
        val n = params.loadSize
        return when (params) {
            is LoadParams.Refresh -> {
                val rows = dao.from(chatId, params.key ?: Long.MAX_VALUE, n)
                LoadResult.Page(rows, prevKey = if (params.key == null) null else rows.firstOrNull()?.sortKey, nextKey = if (rows.size < n) null else rows.last().sortKey)
            }
            is LoadParams.Append -> { val rows = dao.older(chatId, params.key, n); LoadResult.Page(rows, prevKey = rows.firstOrNull()?.sortKey, nextKey = if (rows.size < n) null else rows.last().sortKey) }
            is LoadParams.Prepend -> { val rows = dao.newer(chatId, params.key, n).asReversed(); LoadResult.Page(rows, prevKey = if (rows.size < n) null else rows.first().sortKey, nextKey = rows.lastOrNull()?.sortKey) }
        }
    }

    /** Null at the bottom of the chat, so a new message shows at once. Otherwise stay where the person is reading. */
    override fun getRefreshKey(state: PagingState<Long, MessageRow>): Long? {
        val anchor = state.anchorPosition ?: return null
        val top = anchor - state.config.initialLoadSize / 2
        return if (top <= 0 && state.pages.firstOrNull()?.prevKey == null) null else state.closestItemToPosition(maxOf(0, top))?.sortKey
    }
}
