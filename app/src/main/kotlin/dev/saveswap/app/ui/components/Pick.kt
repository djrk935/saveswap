package dev.saveswap.app.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.saveswap.app.ui.Ic

/** The system pickers for a save copied from the PC: one file (a save file or a zip) or one folder. */
class SourcePicker internal constructor(private val file: () -> Unit, private val folder: () -> Unit) {
    fun pickFile() = file()

    fun pickFolder() = folder()
}

/**
 * Pickers whose results go to [onFile] (a document Uri) and [onFolder] (a tree Uri). Picking nothing calls
 * neither. Stage the result with Engine.stageFile / Engine.stageFolder (design rule 5: picks are untrusted).
 */
@Composable
fun rememberSourcePicker(onFile: (Uri) -> Unit, onFolder: (Uri) -> Unit): SourcePicker {
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(onFile) }
    val folders = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(onFolder) }
    return remember(files, folders) { SourcePicker({ files.launch(arrayOf("*/*")) }, { folders.launch(null) }) }
}

/** The two ways in for a PC save, side by side. */
@Composable
fun PickSourceButtons(picker: SourcePicker, modifier: Modifier = Modifier, lead: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PrimaryButton("Pick a file or zip", picker::pickFile, lead, icon = Ic.file)
        SecondaryButton("Pick a folder", picker::pickFolder, icon = Ic.folder)
    }
}
