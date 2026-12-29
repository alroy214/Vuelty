package com.vuelty.travel

import androidx.compose.runtime.Composable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** Unmounted shared review UI. Actual owner screen must supply the one current
 * read-only linked refresh plan, cancel handler and apply callback. No network
 * or repository mutation occurs while this composable is displayed. */
@Composable
internal fun GoogleTripLinkedRefreshReview(plan:GoogleTripLinkedRefresh.Read.Review,enabled:Boolean,busy:Boolean,
    onApprove:(String)->Unit,onCancel:()->Unit){
    NewTripImportReviewDialog(plan.local.review,enabled,busy,
        onConfirm={if(enabled&&!busy)onApprove(plan.local.review.approvalKey)},
        onCancel={if(!busy)onCancel()},refresh=true,previous=plan.local.previous)
}

internal enum class LinkedEventChangeKind { ADDED,CHANGED,REMOVED }
internal data class LinkedEventChange(val kind:LinkedEventChangeKind,val before:DriveSyncEvent?,val after:DriveSyncEvent?)

/** Compare validated immutable stable identities; source tombstones are not inferred calendar deletions. */
internal fun linkedEventChanges(before:List<DriveSyncEvent>,after:List<DriveSyncEvent>):List<LinkedEventChange>{
    val old=before.associateBy{it.eventUid};val next=after.associateBy{it.eventUid}
    require(old.size==before.size&&next.size==after.size)
    return (old.keys+next.keys).sorted().mapNotNull { uid ->
        val a=old[uid];val b=next[uid]
        when{
            a==b||a?.sameContent(b)==true->null
            b==null||b.deleted&&(a?.deleted!=true)->LinkedEventChange(LinkedEventChangeKind.REMOVED,a,b)
            a==null||a.deleted&&!b.deleted->LinkedEventChange(LinkedEventChangeKind.ADDED,a,b)
            else->LinkedEventChange(LinkedEventChangeKind.CHANGED,a,b)
        }
    }
}

internal fun linkedCategoryLabel(category:Category,language:String):String{
    fun word(en:String,he:String,es:String)=when(language){"iw","he"->he;"es"->es;else->en}
    return when(category){
        Category.STAY->word("Accommodation","לינה","Alojamiento")
        Category.TRANSIT->word("Transport","תחבורה","Transporte")
        Category.SIGHTSEEING->word("Sightseeing","אתרים","Turismo")
        Category.FOOD->word("Food","אוכל","Comida")
        Category.SOCIAL->word("Social","חברה","Social")
        Category.OTHER->word("Other","אחר","Otro")
    }
}

/** Render the actual validated category/color for each version, not merely the new one. */
@Composable
internal fun LinkedEventVersion(label:String,row:DriveSyncEvent,description:String,language:String,tag:String){
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
        Box(Modifier.size(16.dp).background(Color(android.graphics.Color.parseColor(row.colorHex)))
            .testTag(tag+"-color"))
        Text(label+": "+linkedCategoryLabel(row.category,language)+" · "+description,Modifier.testTag(tag))
    }
}
