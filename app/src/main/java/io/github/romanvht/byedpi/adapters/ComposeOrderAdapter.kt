package io.github.romanvht.byedpi.adapters

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.StrategyResult

/** Порядок стратегий в собираемой команде и привязка стратегии к сервису. */
class ComposeOrderAdapter(
    strategies: List<StrategyResult>,
    private val onChanged: () -> Unit,
) : RecyclerView.Adapter<ComposeOrderAdapter.Holder>() {

    enum class Target(val label: Int) {
        All(R.string.compose_target_all),
        YouTube(R.string.compose_target_youtube),
        Instagram(R.string.compose_target_instagram),
    }

    class Item(val strategy: StrategyResult, var target: Target = Target.All)

    val items = strategies.map { Item(it) }.toMutableList()

    private val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
    ) {
        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition, dragging = true)
            return true
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            // Стрелки «выше» зависят от позиции: обновляем строки, когда палец отпущен
            recyclerView.post { notifyItemRangeChanged(0, items.size) }
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
        override fun isLongPressDragEnabled(): Boolean = true
    })

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val handle: ImageView = view.findViewById(R.id.dragHandle)
        val command: TextView = view.findViewById(R.id.composeCommand)
        val score: TextView = view.findViewById(R.id.composeScore)
        val target: MaterialButton = view.findViewById(R.id.composeTarget)
        val up: ImageButton = view.findViewById(R.id.composeUp)
    }

    fun attach(recyclerView: RecyclerView) {
        recyclerView.adapter = this
        touchHelper.attachToRecyclerView(recyclerView)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val holder = Holder(LayoutInflater.from(parent.context)
            .inflate(R.layout.item_compose_strategy, parent, false))
        holder.handle.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
            false
        }
        holder.up.setOnClickListener {
            val position = holder.bindingAdapterPosition
            if (position > 0) move(position, position - 1)
        }
        holder.target.setOnClickListener {
            val position = holder.bindingAdapterPosition
            if (position == RecyclerView.NO_POSITION) return@setOnClickListener
            val item = items[position]
            item.target = Target.entries[(item.target.ordinal + 1) % Target.entries.size]
            notifyItemChanged(position)
            onChanged()
        }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val context = holder.itemView.context
        holder.command.text = item.strategy.command
        holder.score.text = context.getString(R.string.compose_score,
            item.strategy.successPercentage, item.strategy.successCount, item.strategy.totalRequests)
        holder.target.text = context.getString(item.target.label)
        holder.up.isEnabled = position > 0
        holder.up.alpha = if (position > 0) 1f else 0.3f
    }

    override fun getItemCount(): Int = items.size

    private fun move(from: Int, to: Int, dragging: Boolean = false) {
        if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION || from == to) return
        items.add(to, items.removeAt(from))
        notifyItemMoved(from, to)
        if (!dragging) {
            notifyItemChanged(from)
            notifyItemChanged(to)
        }
        onChanged()
    }
}
