package app.custom.themedefaults

import app.reseam.patch.CompatiblePackage
import app.reseam.patch.patch

/**
 * Changes only the default values of Anddea's dark and light theme settings.
 *
 * The Anddea Settings for YouTube patch must run before this patch so its
 * settings.json exists. If either requested value is not offered by the
 * corresponding setting, the patch safely skips its own edit.
 */
val setCustomThemeDefaults = patch(ThemeDefaultsStrings.setCustomThemeDefaults) {
    description(ThemeDefaultsStrings.setCustomThemeDefaultsDescription)
    compatibleWith(
        CompatiblePackage(name = "com.google.android.youtube"),
    )

    val darkThemeDefault = stringOption(
        key = "dark_theme",
        title = ThemeDefaultsStrings.darkThemeDefaultTitle,
        description = ThemeDefaultsStrings.darkThemeDefaultDescription,
        default = "custom",
    )
    val lightThemeDefault = stringOption(
        key = "light_theme",
        title = ThemeDefaultsStrings.lightThemeDefaultTitle,
        description = ThemeDefaultsStrings.lightThemeDefaultDescription,
        default = "custom",
    )
    val darkThemeKey = stringOption(
        key = "dark_theme_key",
        title = ThemeDefaultsStrings.darkThemeKeyTitle,
        description = ThemeDefaultsStrings.darkThemeKeyDescription,
        default = "morphe_dark_theme",
    )
    val lightThemeKey = stringOption(
        key = "light_theme_key",
        title = ThemeDefaultsStrings.lightThemeKeyTitle,
        description = ThemeDefaultsStrings.lightThemeKeyDescription,
        default = "morphe_light_theme",
    )

    afterWrite {
        try {
            val darkValue = options[darkThemeDefault]
            val lightValue = options[lightThemeDefault]
            val darkKey = options[darkThemeKey]
            val lightKey = options[lightThemeKey]

            val inputApk = output.file
            val replacementApk = tempFile("custom-theme-defaults.apk")
            val result = ApkZipEntryUpdater.updateJsonEntry(
                inputApk = inputApk,
                outputApk = replacementApk,
                entryName = "assets/reseam/rvx-patches/settings.json",
                darkThemeDefault = darkValue,
                lightThemeDefault = lightValue,
                darkThemeKey = darkKey,
                lightThemeKey = lightKey,
            )

            // Replace the APK only after every parsing, ZIP, and verification
            // check succeeds. On failure, the original output remains intact.
            output.replace(replacementApk)
            result.changes.forEach { change ->
                log.info("${change.key}: default '${change.oldValue}' -> '${change.newValue}'")
            }
            log.info(
                "Updated ${result.changes.size} YouTube theme default(s): " +
                    "dark='$darkKey:$darkValue', light='$lightKey:$lightValue'.",
            )
        } catch (failure: Exception) {
            log.info(
                "WARNING: Custom Theme Defaults was skipped; the APK is unchanged by this patch. " +
                    "Reason: ${failure.message ?: failure::class.simpleName}",
            )
        }
    }
}
