package com.spop.poverlay

/** What Grupetto starts when "Start with the tablet" is enabled. */
enum class BootStartMode(val label: String, val detail: String) {
    Overlay(
        label = "Show overlay",
        detail = "Start the floating overlay and sensor bridge on boot.",
    ),
    Headless(
        label = "Headless bridge",
        detail = "Run enabled bike broadcasts in the background with no floating overlay. Tap the notification to show the overlay or stop.",
    );

    companion object {
        fun fromName(name: String?): BootStartMode =
            entries.firstOrNull { it.name == name } ?: Overlay
    }
}
