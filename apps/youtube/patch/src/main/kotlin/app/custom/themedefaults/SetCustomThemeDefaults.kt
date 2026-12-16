package app.custom.themedefaults

import app.morphe.patches.youtube.utils.settings.settingsPatch
import app.reseam.patch.CompatiblePackage
import app.reseam.patch.patch

/**
 * Changes only the default values of Anddea's dark and light theme settings.
 *
 * The Settings for YouTube patch is a hard dependency: it creates the settings
 * asset that this patch edits. The edit is made in afterWrite because the
 * settings host serializes its JSON only after all settings contributions
 * have been registered.
 *
 * If this patch's own post-processing cannot safely recognize or update the
 * generated settings asset, it logs a warning and leaves the APK unchanged.
 * Failures in the required Anddea settingsPatch are not caught here: Reseam
 * still treats those as patch failures.
 */
val setCustomThemeDefaults = patch(ThemeDefaultsStrings.setCustomThemeDefaults) {
    description(ThemeDefaultsStrings.setCustomThemeDefaultsDescription)
    compatibleWith(
        CompatiblePackage(
            name = "com.google.android.youtube",
            versions = listOf(
                "21.45.90",
                "21.39.525",
                "21.13.164",
                "20.21.37",
                "20.05.46",
                "19.28.42",
            ),
        ),
    )
    dependsOn(settingsPatch)

    afterWrite {
        try {
            val inputApk = output.file
            val replacementApk = tempFile("custom-theme-defaults.apk")
            val result = ApkZipEntryUpdater.updateJsonEntry(
                inputApk = inputApk,
                outputApk = replacementApk,
                entryName = "assets/reseam/rvx-patches/settings.json",
            )

            // Replace the APK only after every parsing, ZIP, and verification
            // check succeeds. On failure, the original output remains intact.
            output.replace(replacementApk)
            result.changes.forEach { change ->
                log.info("${change.key}: default '${change.oldValue}' -> 'custom'")
            }
            log.info("Updated ${result.changes.size} YouTube theme default(s) in settings.json.")
        } catch (failure: Exception) {
            log.info(
                "WARNING: Custom Theme Defaults was skipped; the APK is unchanged by this patch. " +
                    "Reason: ${failure.message ?: failure::class.simpleName}",
            )
        }
    }
}
