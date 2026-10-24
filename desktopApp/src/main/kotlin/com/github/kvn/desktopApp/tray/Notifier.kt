package com.github.kvn.desktopApp.tray

/** Delivers an [Announcement] to the desktop's notification service, whichever that is. */
interface Notifier {
    fun notify(announcement: Announcement)
}

/** Where nothing can show one. */
object NoNotifier : Notifier {
    override fun notify(announcement: Announcement) = Unit
}
