package me.wcy.music.comment

import me.wcy.music.databinding.ItemCommentHeaderBinding
import me.wcy.radapter3.RItemBinder

class CommentHeaderBinder : RItemBinder<ItemCommentHeaderBinding, CommentHeaderData>() {
    override fun onBind(
        viewBinding: ItemCommentHeaderBinding,
        item: CommentHeaderData,
        position: Int
    ) {
        viewBinding.tvHeaderTitle.text = item.title
    }
}
