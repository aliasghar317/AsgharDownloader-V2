package com.asghar.downloader.utils

/** Stable message IDs; the original English strings are fallbacks, not JSON keys. */
internal object LiveMessageIds {
    private val ids = mapOf(
        "Updates are being fetched" to "updates_are_being_fetched",
        "An update is already running…" to "an_update_is_already_running",
        "Update in progress…" to "update_in_progress",
        "No valid video link was found in the share." to "no_valid_video_link_was_found_in_the_share",
        "Downloader is still preparing" to "downloader_is_still_preparing",
        "Invalid or unsupported URL" to "invalid_or_unsupported_url",
        "Select a quality first" to "select_a_quality_first",
        "Could not start the download. Please try again." to "could_not_start_the_download_please_try_again",
        "Could not open link" to "could_not_open_link",
        "The crash was copied. Paste it in the chat." to "the_crash_was_copied_paste_it_in_the_chat",
        "Screen is locked. Tap the lock icon to unlock." to "screen_is_locked_tap_the_lock_icon_to_unlock",
        "This file cannot be played." to "this_file_cannot_be_played",
        "This video cannot be resized" to "this_video_cannot_be_resized",
        "This phone has no sound effects" to "this_phone_has_no_sound_effects",
        "This phone has only one sound effect" to "this_phone_has_only_one_sound_effect",
        "This is the last video" to "this_is_the_last_video",
        "Floating window works while a video is playing." to "floating_window_works_while_a_video_is_playing",
        "Screen locked. Tap the padlock to unlock." to "screen_locked_tap_the_padlock_to_unlock",
        "Cookies are already saved. Import a file or paste new cookies to replace them." to "cookies_are_already_saved_import_a_file_or_paste",
        "Built-in cookies disabled." to "built_in_cookies_disabled",
        "File path not available" to "file_path_not_available",
        "Paste a video link" to "paste_a_video_link",
        "Welcome" to "welcome",
        "Paste a video link, choose your" to "paste_a_video_link_choose_your",
        "preferred quality, and tap Download." to "preferred_quality_and_tap_download",
        "Get Started" to "get_started",
        "COOKIES SAVED (VPN OFF)" to "cookies_saved_vpn_off",
        "COOKIES EXPIRED⚠️" to "cookies_expired",
        "COOKIES NEED REFRESH⚠️" to "cookies_need_refresh",
        "COOKIES ADDED⚠️" to "cookies_added",
        "COOKIES ADDED✅" to "cookies_added_2",
        "NO COOKIES❌" to "no_cookies",
        "NOT SIGNED IN⚠️" to "not_signed_in",
        "Built-in cookies restored." to "built_in_cookies_restored",
        "The built-in cookies could not be restored." to "the_built_in_cookies_could_not_be_restored",
        "All cookies cleared. Paste fresh cookies and tap Save to add them again." to "all_cookies_cleared_paste_fresh_cookies_and_tap_",
        "Built-in cookies cleared. Paste fresh cookies and tap Save to add them again." to "built_in_cookies_cleared_paste_fresh_cookies_and",
        "All cookies" to "all_cookies",
        "Cookies: VPN only" to "cookies_vpn_only",
        "Downloading…" to "downloading",
        "Starting…" to "starting"
    )
    fun id(original: String): String? = ids[original]
}
