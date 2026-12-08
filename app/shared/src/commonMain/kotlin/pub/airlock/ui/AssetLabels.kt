package pub.airlock.ui

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.stringResource
import pub.airlock.domain.Asset
import pub.airlock.domain.PreciousMetal
import pub.airlock.domain.PreciousMetals
import pub.airlock.domain.TokenDefinition
import pub.airlock.resources.*

@Composable
private fun metalLabel(value: String, metal: PreciousMetal?): String =
    when (metal) {
        PreciousMetal.GOLD -> "$value (${stringResource(Res.string.metal_gold)})"
        PreciousMetal.SILVER -> "$value (${stringResource(Res.string.metal_silver)})"
        null -> value
    }

@Composable
internal fun Asset.labeledSymbol(): String = metalLabel(symbol, PreciousMetals.kind(this))

@Composable internal fun Asset.labeledName(): String = metalLabel(name, PreciousMetals.kind(this))

@Composable
internal fun TokenDefinition.labeledSymbol(): String = metalLabel(symbol, PreciousMetals.kind(this))
