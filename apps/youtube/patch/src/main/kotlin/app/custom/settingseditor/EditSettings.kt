package app.custom.settingseditor

import app.reseam.patch.CompatiblePackage
import app.reseam.patch.patch

val editSettings = patch(SettingsEditorStrings.editSettings) {
    description(SettingsEditorStrings.editSettingsDescription)
    compatibleWith(CompatiblePackage(name = "com.google.android.youtube"))
    val changes = stringOption(
        key = "changes",
        title = SettingsEditorStrings.changesTitle,
        description = SettingsEditorStrings.changesDescription,
        default = "[]",
    )
    afterWrite {
        try {
            val replacementApk = tempFile("universal-settings-editor.apk")
            val result = ApkZipEntryUpdater.updateJsonEntry(
                inputApk = output.file,
                outputApk = replacementApk,
                entryName = "assets/reseam/rvx-patches/settings.json",
                changesJson = options[changes],
            )
            output.replace(replacementApk)
            result.changes.forEach { change ->
                log.info("${change.key} ${change.path}: ${change.oldValue} -> ${change.newValue}")
            }
            log.info("Universal Settings Editor applied ${result.changes.size} change(s).")
        } catch (failure: Exception) {
            log.info("WARNING: Universal Settings Editor was skipped; no APK changes were made by this patch. Reason: ${failure.message ?: failure::class.simpleName}")
        }
    }
}
