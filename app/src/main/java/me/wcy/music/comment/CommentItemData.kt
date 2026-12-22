package me.wcy.music.comment

import com.google.gson.annotations.SerializedName
import me.wcy.music.common.bean.CommentData

/** 评论列表里的分组标题（精彩评论 / 最新评论）。 */
data class CommentHeaderData(
    @SerializedName("title")
    val title: String = ""
)

/** 评论条目，附带是否热门标记。 */
data class CommentItemData(
    @SerializedName("comment")
    val comment: CommentData = CommentData(),
    @SerializedName("hot")
    val hot: Boolean = false
)
