package com.novum.tv.ui.screen.detail

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import com.novum.tv.model.CastMember
import kotlin.math.abs

/** Saveable values only: a person page can outlive this detail composition or its activity. */
internal class DetailCastReturnState {
    var creditKey by mutableStateOf<String?>(null)
    var personId: String? = null
    var creditIndex = 0
    var columnIndex = 0
    var columnOffset = 0
    var rowIndex = 0
    var rowOffset = 0
    var request by mutableIntStateOf(0)
    var pendingReturn by mutableStateOf(false)

    fun capture(index: Int, key: String, member: CastMember, column: LazyListState, row: LazyListState) {
        creditKey = key
        personId = member.id
        creditIndex = index
        columnIndex = column.firstVisibleItemIndex
        columnOffset = column.firstVisibleItemScrollOffset
        rowIndex = row.firstVisibleItemIndex
        rowOffset = row.firstVisibleItemScrollOffset
        pendingReturn = true
        request++
    }

    companion object {
        val Saver = listSaver<DetailCastReturnState, Any>(
            save = {
                listOf(it.creditKey.orEmpty(), it.personId.orEmpty(), it.creditIndex,
                    it.columnIndex, it.columnOffset, it.rowIndex, it.rowOffset, it.request, it.pendingReturn)
            },
            restore = { values ->
                DetailCastReturnState().apply {
                    creditKey = (values[0] as String).takeIf(String::isNotEmpty)
                    personId = (values[1] as String).takeIf(String::isNotEmpty)
                    creditIndex = values[2] as Int
                    columnIndex = values[3] as Int
                    columnOffset = values[4] as Int
                    rowIndex = values[5] as Int
                    rowOffset = values[6] as Int
                    request = values[7] as Int
                    pendingReturn = values.getOrNull(8) as? Boolean ?: (creditKey != null)
                }
            },
        )
    }
}

/** Stable across unrelated insertions; repeated people and repeated identical credits stay unique. */
internal fun castCreditKeys(cast: List<CastMember>): List<String> {
    val occurrences = mutableMapOf<String, Int>()
    return cast.map { member ->
        val person = member.id?.let { "id:$it" } ?: "name:${member.name}"
        val role = member.role.orEmpty()
        val identity = "${person.length}:$person:${role.length}:$role"
        val occurrence = occurrences.getOrDefault(identity, 0)
        occurrences[identity] = occurrence + 1
        "$identity:$occurrence"
    }
}

internal fun restoredCastIndex(cast: List<CastMember>, keys: List<String>, target: DetailCastReturnState): Int? {
    if (target.creditKey == null) return null
    val exact = keys.indexOf(target.creditKey)
    if (exact >= 0 && cast[exact].id != null) return exact
    val samePerson = cast.indices.filter { cast[it].id != null && cast[it].id == target.personId }
    val candidates = samePerson.ifEmpty { cast.indices.filter { cast[it].id != null } }
    return candidates.minByOrNull { abs(it - target.creditIndex) }
}
