package app.custom.themedefaults

import app.reseam.patch.CompatiblePackage
import app.reseam.patch.patch

/**
 * Changes Anddea's dark/light theme defaults and optionally their custom colors.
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
    val darkThemeColorDefault = stringOption(
        key = "dark_theme_custom_color",
        title = ThemeDefaultsStrings.darkThemeColorTitle,
        description = ThemeDefaultsStrings.darkThemeColorDescription,
        default = "",
    )
    val lightThemeColorDefault = stringOption(
        key = "light_theme_custom_color",
        title = ThemeDefaultsStrings.lightThemeColorTitle,
        description = ThemeDefaultsStrings.lightThemeColorDescription,
        default = "",
    )
    val darkThemeColorKey = stringOption(
        key = "dark_theme_custom_color_key",
        title = ThemeDefaultsStrings.darkThemeColorKeyTitle,
        description = ThemeDefaultsStrings.darkThemeColorKeyDescription,
        default = "morphe_dark_theme_custom_color",
    )
    val lightThemeColorKey = stringOption(
        key = "light_theme_custom_color_key",
        title = ThemeDefaultsStrings.lightThemeColorKeyTitle,
        description = ThemeDefaultsStrings.lightThemeColorKeyDescription,
        default = "morphe_light_theme_custom_color",
    )

    afterWrite {
        try {
            val darkValue = options[darkThemeDefault]
            val lightValue = options[lightThemeDefault]
            val darkKey = options[darkThemeKey]
            val lightKey = options[lightThemeKey]
            val darkColor = options[darkThemeColorDefault]
            val lightColor = options[lightThemeColorDefault]
            val darkColorKey = options[darkThemeColorKey]
            val lightColorKey = options[lightThemeColorKey]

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
                darkThemeColorHex = darkColor,
                lightThemeColorHex = lightColor,
                darkThemeColorKey = darkColorKey,
                lightThemeColorKey = lightColorKey,
            )

            // Replace the APK only after every parsing, ZIP, and verification
            // check succeeds. On failure, the original output remains intact.
            output.replace(replacementApk)
            result.changes.forEach { change ->
                log.info("${change.key}: default '${change.oldValue}' -> '${change.newValue}'")
            }
            log.info(
                "Updated ${result.changes.size} YouTube theme default(s): " +
                    "dark='$darkKey:$darkValue', light='$lightKey:$lightValue', " +
                    "darkColor='${darkColorKey}:${darkColor.ifBlank { "unchanged" }}', " +
                    "lightColor='${lightColorKey}:${lightColor.ifBlank { "unchanged" }}'.",
            )
        } catch (failure: Exception) {
            log.info(
                "WARNING: Custom Theme Defaults was skipped; the APK is unchanged by this patch. " +
                    "Reason: ${failure.message ?: failure::class.simpleName}",
            )
        }
    }
}
