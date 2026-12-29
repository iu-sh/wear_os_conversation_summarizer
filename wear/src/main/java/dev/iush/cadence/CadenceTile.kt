package dev.iush.cadence

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders as Layout
import androidx.wear.protolayout.ModifiersBuilders as Mod
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.UUID

// ProtoLayout only launches exported activities without a component permission.
// A public clickable ID alone is not proof of a tap. Give only the permission-bound
// renderer the random capability, stable across process death and cached tiles.
internal object TileTap {
    const val PAST = "past"
    const val RECORD = "record"
    const val EXTRA = "dev.iush.cadence.tile"

    fun recordToken(context: Context): String {
        val prefs = context.getSharedPreferences("tile", Context.MODE_PRIVATE)
        return prefs.getString(RECORD, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(RECORD, it).apply()
        }
    }

    fun read(context: Context, intent: Intent): String? {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val value = runCatching { intent.getStringExtra(EXTRA) }.getOrNull() ?: return null
        return when (value) {
            PAST -> PAST
            recordToken(context) -> RECORD
            else -> null
        }
    }
}

class CadenceTile : TileService() {
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<Tile> {
        val device = requestParams.deviceConfiguration
        val size = minOf(device.screenWidthDp, device.screenHeightDp).coerceIn(160, 240).toFloat()
        val face = WatchFaceLayout(size)
        val wave = Layout.Row.Builder().setVerticalAlignment(Layout.VERTICAL_ALIGN_CENTER)
        face.bars.forEachIndexed { index, height ->
            if (index > 0) wave.addContent(Layout.Spacer.Builder().setWidth(dp(face.barGap)).build())
            wave.addContent(Layout.Box.Builder().setWidth(dp(face.barWidth)).setHeight(dp(height))
                .setModifiers(Mod.Modifiers.Builder().setBackground(background(R.color.coral, face.barWidth / 2)).build())
                .build())
        }
        val controls = Layout.Column.Builder().setHorizontalAlignment(Layout.HORIZONTAL_ALIGN_CENTER)
            .addContent(wave.build())
            .addContent(Layout.Spacer.Builder().setHeight(dp(face.waveGap)).build())
            .addContent(button(true, face.recordWidth, face.recordHeight))
            .addContent(Layout.Spacer.Builder().setHeight(dp(face.buttonGap)).build())
            .addContent(button(false, face.pastWidth, face.pastHeight)).build()
        val root = Layout.Box.Builder().setWidth(expand()).setHeight(expand())
            .setVerticalAlignment(Layout.VERTICAL_ALIGN_CENTER)
            .setHorizontalAlignment(Layout.HORIZONTAL_ALIGN_CENTER)
            .setModifiers(Mod.Modifiers.Builder().setBackground(background(R.color.ink, 0f)).build())
            .addContent(controls).build()
        return Futures.immediateFuture(Tile.Builder().setResourcesVersion("1")
            .setTileTimeline(Timeline.fromLayoutElement(root)).build())
    }

    private fun background(color: Int, radius: Float) = Mod.Background.Builder()
        .setColor(argb(getColor(color))).setCorner(Mod.Corner.Builder().setRadius(dp(radius)).build()).build()

    private fun button(record: Boolean, width: Float, height: Float): Layout.Box {
        val label = getString(if (record) R.string.record else R.string.past)
        val value = if (record) TileTap.recordToken(this) else TileTap.PAST
        val action = ActionBuilders.launchAction(ComponentName(this, MainActivity::class.java),
            mapOf(TileTap.EXTRA to ActionBuilders.stringExtra(value)))
        val modifiers = Mod.Modifiers.Builder()
            .setClickable(Mod.Clickable.Builder().setId(if (record) TileTap.RECORD else TileTap.PAST)
                .setOnClick(action).build())
            .setSemantics(Mod.Semantics.Builder().setRole(Mod.SEMANTICS_ROLE_BUTTON)
                .setContentDescription(label).build())
            .setBackground(background(if (record) R.color.coral else R.color.slate, height / 2)).build()
        val font = Layout.FontStyle.Builder().setSize(sp(if (record) 20f else 17f))
            .setWeight(Layout.FONT_WEIGHT_BOLD).setColor(argb(getColor(if (record) R.color.ink else R.color.paper))).build()
        val content = Layout.Row.Builder().setVerticalAlignment(Layout.VERTICAL_ALIGN_CENTER)
        if (record) {
            content.addContent(Layout.Box.Builder().setWidth(dp(11f)).setHeight(dp(11f))
                .setModifiers(Mod.Modifiers.Builder().setBackground(background(R.color.ink, 5.5f)).build()).build())
            content.addContent(Layout.Spacer.Builder().setWidth(dp(7f)).build())
        }
        content.addContent(Layout.Text.Builder().setText(label).setFontStyle(font).build())
        return Layout.Box.Builder().setWidth(dp(width)).setHeight(dp(height))
            .setHorizontalAlignment(Layout.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(Layout.VERTICAL_ALIGN_CENTER)
            .setModifiers(modifiers).addContent(content.build()).build()
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion("1").build())
}
