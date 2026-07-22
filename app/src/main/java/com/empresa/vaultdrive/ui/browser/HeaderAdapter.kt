package com.empresa.vaultdrive.ui.browser

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.empresa.vaultdrive.databinding.HeaderPinnedBinding

class HeaderAdapter(
    private val onBindHeader: (HeaderPinnedBinding) -> Unit
) : RecyclerView.Adapter<HeaderAdapter.HeaderVH>() {

    private var binding: HeaderPinnedBinding? = null

    inner class HeaderVH(val b: HeaderPinnedBinding) : RecyclerView.ViewHolder(b.root)

    // ViewType único para que ConcatAdapter no lo confunda con los items de FileAdapter
    override fun getItemViewType(position: Int) = VIEW_TYPE_HEADER

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HeaderVH {
        val b = HeaderPinnedBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        binding = b
        onBindHeader(b)   // llamar onBind aquí también para que hb se inicialice antes del primer draw
        return HeaderVH(b)
    }

    override fun onBindViewHolder(holder: HeaderVH, position: Int) {
        binding = holder.b
        onBindHeader(holder.b)
    }

    override fun getItemCount() = 1

    fun currentBinding(): HeaderPinnedBinding? = binding

    companion object {
        const val VIEW_TYPE_HEADER = Int.MAX_VALUE
    }
}
