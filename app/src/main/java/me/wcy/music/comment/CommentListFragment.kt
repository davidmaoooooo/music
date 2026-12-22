package me.wcy.music.comment

import android.view.View
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import me.wcy.music.common.BaseMusicFragment
import me.wcy.music.common.bean.CommentData
import me.wcy.music.consts.RoutePath
import me.wcy.music.databinding.FragmentCommentListBinding
import me.wcy.music.discover.DiscoverApi
import me.wcy.radapter3.RAdapter
import me.wcy.router.annotation.Route
import top.wangchenyan.common.ext.toast
import top.wangchenyan.common.ext.viewBindings

@Route(RoutePath.COMMENT_LIST)
@AndroidEntryPoint
class CommentListFragment : BaseMusicFragment() {
    private companion object {
        private const val PAGE_SIZE = 30
    }

    private val viewBinding by viewBindings<FragmentCommentListBinding>()
    private val adapter by lazy { RAdapter<Any>() }
    private val hotComments = mutableListOf<CommentData>()
    private val normalComments = mutableListOf<CommentData>()
    private var songId = 0L
    private var total = 0
    private var loadingMore = false
    private var hasMore = true

    override fun getRootView(): View {
        return viewBinding.root
    }

    override fun isUseLoadSir(): Boolean {
        return true
    }

    override fun getLoadSirTarget(): View {
        return viewBinding.content
    }

    override fun onReload() {
        super.onReload()
        loadData(false)
    }

    override fun onLazyCreate() {
        super.onLazyCreate()
        songId = getRouteArguments().getLongExtra("id", 0)
        val title = getRouteArguments().getStringExtra("title").orEmpty()
        getTitleLayout()?.setTitleText(if (title.isEmpty()) "评论" else "评论: $title")
        if (songId <= 0) {
            finish()
            return
        }

        adapter.register(CommentHeaderBinder())
        adapter.register(CommentItemBinder())
        viewBinding.recyclerView.adapter = adapter
        viewBinding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || loadingMore || hasMore.not()) return
                val layoutManager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (layoutManager.findLastVisibleItemPosition() >= adapter.getDataList().size - 5) {
                    loadData(true)
                }
            }
        })
        viewBinding.tvFooter.setOnClickListener {
            if (!loadingMore && hasMore) {
                loadData(true)
            }
        }
        loadData(false)
    }

    private fun loadData(loadMore: Boolean) {
        if (loadingMore) return
        loadingMore = true
        lifecycleScope.launch {
            var footerRetry = false
            if (loadMore) {
                showFooterLoading()
            } else {
                viewBinding.tvFooter.isVisible = false
                showLoadSirLoading()
            }
            kotlin.runCatching {
                DiscoverApi.get().getMusicComments(
                    songId,
                    limit = PAGE_SIZE,
                    offset = if (loadMore) normalComments.size else 0
                )
            }.onSuccess { data ->
                if (loadMore.not()) {
                    hotComments.clear()
                    normalComments.clear()
                    total = data.total
                }
                if (loadMore.not()) {
                    hotComments.addAll(
                        dedupComments(
                            data.hotComments.filter { it.commentId > 0 || it.content.isNotBlank() }
                        )
                    )
                }
                val hotIds = hotComments.mapNotNull { it.commentId.takeIf { id -> id > 0 } }.toSet()
                val incoming = data.comments
                    .filter { it.commentId > 0 || it.content.isNotBlank() }
                    .filterNot { it.commentId > 0 && it.commentId in hotIds }
                if (loadMore.not()) {
                    normalComments.addAll(dedupComments(incoming))
                } else {
                    val existing = normalComments
                        .mapNotNull { it.commentId.takeIf { id -> id > 0 } }
                        .toSet()
                    normalComments.addAll(
                        dedupComments(
                            incoming.filterNot { it.commentId > 0 && it.commentId in existing }
                        )
                    )
                }
                if (loadMore.not() && total <= 0) {
                    total = hotComments.size + normalComments.size
                }
                hasMore = data.more
                val items = buildItems()
                if (items.isEmpty()) {
                    showLoadSirEmpty()
                } else {
                    showLoadSirSuccess()
                    adapter.refresh(items)
                }
            }.onFailure { error ->
                if (loadMore.not()) {
                    showLoadSirError(error.message ?: "评论加载失败")
                } else {
                    footerRetry = true
                    showFooterRetry()
                    toast("评论加载失败")
                }
            }
            loadingMore = false
            if (!footerRetry) {
                updateFooter()
            }
        }
    }

    private fun dedupComments(list: List<CommentData>): List<CommentData> {
        val seen = HashSet<String>()
        return list.filter { comment ->
            val key = if (comment.commentId > 0) {
                "id:${comment.commentId}"
            } else {
                "${comment.user.userId}:${comment.time}:${comment.content}"
            }
            seen.add(key)
        }
    }

    private fun buildItems(): List<Any> {
        val items = mutableListOf<Any>()
        if (total > 0) {
            items.add(CommentHeaderData("评论 $total"))
        }
        if (hotComments.isNotEmpty()) {
            items.add(CommentHeaderData("精彩评论"))
            hotComments.forEach { items.add(CommentItemData(it, hot = true)) }
        }
        if (normalComments.isNotEmpty()) {
            items.add(CommentHeaderData("最新评论"))
            normalComments.forEach { items.add(CommentItemData(it, hot = false)) }
        }
        return items
    }

    private fun showFooterLoading() {
        viewBinding.tvFooter.isVisible = true
        viewBinding.tvFooter.text = "加载中…"
    }

    private fun showFooterRetry() {
        viewBinding.tvFooter.isVisible = true
        viewBinding.tvFooter.text = "加载失败，点击重试"
    }

    private fun updateFooter() {
        if (loadingMore) return
        if (hasMore) {
            viewBinding.tvFooter.isVisible = false
        } else if (normalComments.isNotEmpty() || hotComments.isNotEmpty()) {
            viewBinding.tvFooter.isVisible = true
            viewBinding.tvFooter.text = "没有更多评论了"
        } else {
            viewBinding.tvFooter.isVisible = false
        }
    }
}
