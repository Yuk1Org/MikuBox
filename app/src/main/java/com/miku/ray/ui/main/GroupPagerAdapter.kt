package com.miku.ray.ui.main

import android.annotation.SuppressLint
import androidx.fragment.app.FragmentActivity
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.miku.ray.dto.GroupMapItem

class GroupPagerAdapter(activity: FragmentActivity, var groups: List<GroupMapItem>) : FragmentStateAdapter(activity) {
    private val idByGroupId = LinkedHashMap<String, Long>()
    private var nextItemId = 1L

    init {
        registerGroupIds(groups)
    }

    private fun registerGroupIds(items: List<GroupMapItem>) {
        items.forEach { stableIdFor(it.id) }
    }

    private fun stableIdFor(groupId: String): Long =
        idByGroupId.getOrPut(groupId) { nextItemId++ }

    override fun getItemCount(): Int = groups.size
    override fun createFragment(position: Int) = GroupServerFragment.newInstance(groups[position].id)
    override fun getItemId(position: Int): Long = stableIdFor(groups[position].id)
    override fun containsItem(itemId: Long): Boolean = groups.any { idByGroupId[it.id] == itemId }

    @SuppressLint("NotifyDataSetChanged")
    fun update(groups: List<GroupMapItem>) {
        registerGroupIds(groups)
        this.groups = groups
        notifyDataSetChanged()
    }
}
