package me.wcy.music.comment

import androidx.core.view.isVisible
import me.wcy.music.databinding.ItemCommentBinding
import me.wcy.radapter3.RItemBinder
import top.wangchenyan.common.ext.loadAvatar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CommentItemBinder : RItemBinder<ItemCommentBinding, CommentItemData>() {
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("MM-dd", Locale.getDefault())
    private val fullDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

    override fun onBind(viewBinding: ItemCommentBinding, item: CommentItemData, position: Int) {
        val comment = item.comment
        viewBinding.ivAvatar.loadAvatar(comment.user.avatarUrl)
        viewBinding.tvUser.text = comment.user.nickname.ifEmpty { "网易云用户" }
        viewBinding.tvHot.isVisible = item.hot
        viewBinding.tvContent.text = comment.content
        viewBinding.tvTime.text = formatTime(comment.time)
        viewBinding.tvLike.text = comment.likedCount.coerceAtLeast(0).toString()
        viewBinding.ivLike.isSelected = comment.liked

        val reply = comment.beReplied.firstOrNull()
        if (reply != null && reply.content.isNotEmpty()) {
            viewBinding.tvReply.isVisible = true
            val nickname = reply.user.nickname.ifEmpty { "网易云用户" }
            viewBinding.tvReply.text = "回复 @$nickname：${reply.content}"
        } else {
            viewBinding.tvReply.isVisible = false
        }
    }

    private fun formatTime(timeMs: Long): String {
        if (timeMs <= 0L) return ""
        val now = System.currentTimeMillis()
        val diff = now - timeMs
        return when {
            diff in 0L until 60_000L -> "刚刚"
            diff in 60_000L until 3_600_000L -> "${diff / 60_000L}分钟前"
            diff in 3_600_000L until 86_400_000L -> "${diff / 3_600_000L}小时前"
            diff in 86_400_000L until 172_800_000L -> "昨天 ${timeFormat.format(Date(timeMs))}"
            diff in 172_800_000L until 31_536_000_000L -> dateFormat.format(Date(timeMs))
            else -> fullDateFormat.format(Date(timeMs))
        }
    }
}
