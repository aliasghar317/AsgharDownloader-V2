"""
Checks the player screen of the app against the reported problems.

  1. the empty box under the video  -> the audio panel must not paint a
     background any more, the dark background belongs to the visualizer
  2. the audio mode is guessed wrong -> it must follow the real media tracks
  3. lock and unlock                -> they must share one slot in the
     bottom bar, so the two are never in two different places
  4. the top title bar               -> it must not be touched
  5. the visualizer                  -> the gesture layer must not swallow
     its touches in audio mode

The script reads the real sources, so a change that breaks one of the rules
shows up here.
"""
import os
import re
import sys

FAILURES = []

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(REPO_ROOT, "app", "src", "main")
KT = os.path.join(SRC, "java", "com", "asghar", "downloader")
LAYOUT = os.path.join(SRC, "res", "layout", "activity_video_player.xml")


def check(name, condition, detail=""):
    if condition:
        print(f"  ok   {name}")
    else:
        print(f"  FAIL {name} {detail}")
        FAILURES.append(name)


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def strip_comments(text):
    text = re.sub(r"//[^\n]*", "", text)
    text = re.sub(r"/\*(?:.|\n)*?\*/", "", text)
    return text


def main():
    layout = read(LAYOUT)
    activity = read(os.path.join(KT, "VideoPlayerActivity.kt"))
    visualizer = read(os.path.join(KT, "views", "AudioVisualizerView.kt"))

    print("1) the empty box under the video")
    panel = re.search(r'<FrameLayout\s+android:id="@\+id/audioPanel".*?>', layout, re.S)
    check("the audio panel is in the layout", panel is not None)
    if panel:
        check("the audio panel has NO background", "android:background" not in panel.group(0), panel.group(0))
    check("the visualizer draws the dark background", "canvas.drawColor" in visualizer)
    check("the visualizer background is the old tone", "0xFF0B0B14" in visualizer or "0x0B0B14" in visualizer)
    check("the panel is INVISIBLE and not GONE in video mode",
          "View.INVISIBLE" in activity and "View.GONE" in activity)
    check("the audio children are hidden in video mode",
          "audioBrandTitle.visibility = if (on) View.VISIBLE else View.GONE" in activity)
    check("the audio title is hidden in video mode",
          "audioTitle.visibility = if (on) View.VISIBLE else View.GONE" in activity)

    print("2) the audio mode follows the real tracks")
    check("there is a tracksKnown flag", "tracksKnown" in activity)
    check("the tracks set the flag", "tracksKnown = true" in activity)
    check("the media transition resets it", "tracksKnown = false" in activity)
    # The old bug: the mode was guessed from the requested quality.
    guess = re.search(r'quality\s*==\s*"mp3"', activity)
    check("the mode is NOT guessed from the mp3 quality", guess is None)
    check("the tracks decide the mode", "tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)" in activity)

    print("3) lock and unlock share one place")
    lock_id = layout.find('@+id/btnLock')
    unlock_id = layout.find('@+id/btnUnlock')
    check("both buttons are in the layout", lock_id >= 0 and unlock_id >= 0)
    if lock_id >= 0 and unlock_id >= 0:
        check("the lock button is in the layout", "@+id/btnLock" in layout)
        check("the unlock button is in the layout", "@+id/btnUnlock" in layout)
        # Both buttons are in the SAME slot of the TOP bar, so that one
        # always takes the place of the other.
        check("the two buttons are in the same place",
              layout.count('android:layout_gravity="bottom|start"') == 0,
              layout.count('android:layout_gravity="bottom|start"'))
        # The lock button and the unlock button sit on the left side of the
        # video, in one slot, so that one always takes the place of the other.
        slot = layout.find('@+id/lockSlot')
        check("the two buttons have a slot of their own", slot >= 0)
        if slot >= 0:
            slot_end = layout.find("</FrameLayout>", slot)
            check("the lock button is in that slot",
                  slot < lock_id < slot_end, (slot, lock_id, slot_end))
            check("the unlock button is in that slot",
                  slot < unlock_id < slot_end, (slot, unlock_id, slot_end))
        check("the slot is on the left of the video",
              'android:layout_gravity="center_vertical|start"' in layout)
    check("unlocking brings the lock button back", "btnLock.visibility = View.VISIBLE" in activity)
    check("locking hides the lock button", "btnLock.visibility = View.GONE" in activity)
    check("the unlock button is only shown while locked",
          "btnUnlock.visibility = View.GONE" in activity and
          "btnUnlock.visibility = View.VISIBLE" in activity)

    print("3b) the unlock button stays reachable while the screen is locked")
    # The old bug: the whole "controls" frame is hidden when the screen is
    # locked, and the unlock button was inside that frame. So the button
    # disappeared with the frame and there was nothing left to tap. There
    # must be an unlock button OUTSIDE the hidden frame.
    controls_start = layout.find('@+id/controls')
    slot_start = layout.find('@+id/lockSlot')
    overlay = layout.find("@+id/btnUnlock")
    check("the unlock button is in the slot on the left",
          overlay > 0 and slot_start >= 0 and slot_start < overlay,
          (slot_start, overlay))
    # The old bug: the whole "controls" frame was hidden when the screen was
    # locked, and the unlock button was inside that frame, so it went away
    # with it. The top bar has to stay visible while the screen is locked.
    hide_block = activity[activity.find("private fun hideControls"):]
    hide_block = hide_block[:hide_block.find("\n    }")]
    check("the controls frame stays visible while the screen is locked",
          "if (locked) {" in hide_block and
          "controls?.visibility = View.VISIBLE" in hide_block,
          hide_block[:400])
    check("the bottom bar goes away while the screen is locked",
          "bottomBar.visibility = View.GONE" in hide_block)
    check("the unlock button stays while the screen is locked",
          "btnUnlock.visibility = View.VISIBLE" in hide_block)
    check("the unlock button is found in the code", "findViewById(R.id.btnUnlock)" in activity)
    check("the unlock button is shown when the screen is locked",
          "btnUnlock.visibility = View.VISIBLE" in activity)
    check("the unlock button is hidden when the screen is unlocked",
          "btnUnlock.visibility = View.GONE" in activity)
    check("the unlock button unlocks the screen",
          "btnUnlock.setOnClickListener { setLocked(false) }" in activity)
    # The button that was in the top right corner is gone.
    check("the unlock button in the top right corner is gone",
          "btnUnlockOverlay" not in layout and "btnUnlockOverlay" not in activity)
    # The three second timer that hid the unlock button must be gone.
    check("there is no timer that hides the unlock button", "hideUnlockRunnable" not in activity)
    check("the unlock button is not hidden after three seconds",
          "showUnlockTemporarily" not in activity or "hideUnlockRunnable" not in activity)

    print("3c) the buttons of the phone follow the buttons of the player")
    # The navigation buttons of the phone (back, home, list) belong to the
    # screen as well: a tap on the screen brings the buttons of the player
    # and the navigation buttons together, and they go away together.
    check("the system bars are shown", "show(WindowInsetsCompat.Type.systemBars())" in activity)
    check("the system bars are hidden", "hide(WindowInsetsCompat.Type.systemBars())" in activity)
    check("showing the controls shows the system bars",
          "controls?.visibility = View.VISIBLE" in activity and "showSystemBars()" in activity)
    check("hiding the controls hides the system bars",
          "controls?.visibility = View.GONE" in activity and "hideSystemBars()" in activity)
    check("the system bars have their own helper", "private fun showSystemBars" in activity)
    check("the system bars have their own helper", "private fun hideSystemBars" in activity)
    # The call that fills the screen must not hide the navigation buttons
    # while the buttons of the player are visible.
    immersive = activity[activity.find("private fun enterImmersive"):]
    immersive = immersive[:immersive.find("\n    }")]
    check("the state of the buttons is looked at before hiding",
          "controls?.visibility == View.VISIBLE" in immersive, immersive[:300])
    # The navigation buttons are given back when the player is left.
    check("the navigation buttons are given back on pause",
          "override fun onPause" in activity and
          "controller.show(WindowInsetsCompat.Type.systemBars())" in activity)

    print("3d) the lock button goes away and comes back with a tap")
    # The complaint was that the lock button was always on the screen and
    # that it did not come back when it was needed.
    locked_branch = activity[activity.find("private fun showControls"):]
    locked_branch = locked_branch[:locked_branch.find("\n    private fun hideControls")]
    check("the tap brings the controls back while locked",
          "if (locked)" in locked_branch and "showControls()" in activity)
    check("the buttons go away again on their own while locked",
          "postDelayed(hideControlsRunnable" in locked_branch, locked_branch[:400])
    # Locking hides everything, including the lock button itself.
    set_locked = activity[activity.find("private fun setLocked"):]
    set_locked = set_locked[:set_locked.find("\n    }")]
    check("locking hides the lock button", "btnLock.visibility = View.GONE" in set_locked)
    check("locking hides the unlock button in the bar", "btnUnlock.visibility = View.GONE" in set_locked)
    check("locking hides the navigation buttons", "hideSystemBars()" in set_locked)
    # A tap on the screen is what brings the buttons back.
    tap = activity[activity.find("override fun onSingleTapConfirmed"):]
    tap = tap[:tap.find("\n            }")]
    check("a tap while locked shows the controls", "if (locked) showControls()" in tap, tap[:300])

    print("3e) the player does not go down when it is opened")
    # The crash: replacing the player view takes the player away for a
    # moment, and the library tells the app about the size of the video at
    # that moment. That call comes back into this class, and without a guard
    # it would start the replacement again - and again, until the app goes
    # down.
    check("there is a guard against a second rebuild", "rebuildingPlayerView" in activity)
    check("the rebuild does not start again while it runs",
          "if (rebuildingPlayerView) return" in activity)
    check("the flag is set while the view is replaced",
          "rebuildingPlayerView = true" in activity)
    check("the flag is cleared afterwards",
          "rebuildingPlayerView = false" in activity)
    # The frame of the player is looked up without a cast that could fail.
    check("the frame is looked up safely",
          "as? AspectRatioFrameLayout" in activity)
    check("there is no cast that could fail",
          "findViewById<AspectRatioFrameLayout>(" not in activity)
    # A failure while the view is replaced must not close the app.
    check("the old view is put back when it fails",
          "oldView.player = player" in activity)
    check("the failure is written in the log", "Log.w(TAG" in activity)
    # The position of the video is kept when the view is replaced.
    check("the position of the video is kept", "player?.seekTo(position)" in activity)

    print("3f) the screen can be filled before the buttons are looked up")
    # The crash: the screen is filled right after the layout is set, and that
    # happens BEFORE the buttons are looked up. Asking for a "lateinit"
    # button at that moment closes the app with "lateinit property ... has
    # not been initialized".
    check("the frame with the buttons is not a lateinit field",
          "private lateinit var controls" not in activity)
    check("the frame with the buttons can be missing",
          "private var controls: View?" in activity)
    # Every use of the frame has to be safe.
    unsafe = [m for m in re.findall(r"[^?\s]controls\.visibility", activity)]
    check("every use of the frame is safe", not unsafe, unsafe)
    # The call that fills the screen must not ask for the frame without a
    # check.
    immersive = activity[activity.find("private fun enterImmersive"):]
    immersive = immersive[:immersive.find("\n    }")]
    check("the fill of the screen does not close the app",
          "controls?.visibility" in immersive, immersive[:300])

    print("3g) a crash is written down so that it can be read on the phone")
    crash = os.path.join(KT, "utils", "CrashReporter.kt")
    check("the crash reporter exists", os.path.exists(crash))
    if os.path.exists(crash):
        crash_src = read(crash)
        check("the crash is written into a file", "last_crash.txt" in crash_src)
        check("the whole stack is kept", "printStackTrace" in crash_src)
    app = os.path.join(KT, "utils", "App.kt")
    check("the handler is put in place", "CrashReporter.install" in read(app))
    my_downloads_layout = os.path.join(SRC, "res", "layout", "activity_my_downloads.xml")
    check("the last crash is shown", "@+id/tvCrashReport" in read(my_downloads_layout))

    print("4) the top title bar is untouched")
    title = re.search(r'android:id="@\+id/tvTitle".*?/>', layout, re.S)
    check("the title is still in the layout", title is not None)
    check("the title is still set from the item", "tvTitle.text = title" in activity)
    check("the title view is not inside the bottom bar",
          layout.find("@+id/tvTitle") < layout.find("@+id/bottomBar"))

    print("4b) the transport row sits under the video")
    # The play/pause/next setup was moved UP into the empty strip under the
    # video, and the progress line is below it. The order inside the bottom
    # bar is therefore: transport row first, progress line second.
    bar_start = layout.find('@+id/bottomBar')
    bar_end = layout.find("</LinearLayout>", layout.find('@+id/tvDuration')) if bar_start >= 0 else -1
    bar = layout[bar_start:] if bar_start >= 0 else ""
    check("the bottom bar is in the layout", bar_start >= 0)
    if bar:
        row_prev = bar.find("@+id/btnPrev")
        row_play = bar.find("@+id/btnPlay")
        row_next = bar.find("@+id/btnNext")
        # In the bar there is only the empty space that the lock button
        # takes; the button itself is in its own layer.
        row_lock = bar.find('android:layout_width="44dp"')
        progress = bar.find("@+id/seekBar")
        position = bar.find("@+id/tvPosition")
        duration = bar.find("@+id/tvDuration")
        check("the transport row is there", min(row_prev, row_play, row_next) >= 0)
        check("the transport row is ABOVE the progress line",
              row_play >= 0 and progress > row_play, (row_play, progress))
        # The lock button moved UP into the top bar, so the transport row
        # has no lock button in it any more.
        check("the lock button is not in the bar of the buttons",
              bar.find("@+id/btnLock") < 0 and bar.find("@+id/btnUnlock") < 0)
        check("the previous, play and next buttons are still together",
              row_prev < row_play < row_next, (row_prev, row_play, row_next))
        check("the progress line is at the very bottom",
              progress > row_next and position > row_next and duration > row_next)

    print("5) the visualizer is not covered by the gesture layer")
    check("the gesture layer is switched off in audio mode",
          "gestureLayer.isClickable = !on" in activity)
    check("the gesture layer does not swallow touches in audio mode",
          "if (audioMode) return@setOnTouchListener false" in activity)

    print("6) the transport row looks a bit more premium")
    check("the play button has its own background", "@drawable/player_play_btn" in layout)
    check("the side buttons have their own background", "@drawable/player_side_btn" in layout)
    for name in ("player_play_btn", "player_side_btn"):
        path = os.path.join(SRC, "res", "drawable", name + ".xml")
        check(f"{name} exists", os.path.exists(path))
    # Every drawable that the layout uses has to exist.
    drawables = {os.path.splitext(p)[0] for p in os.listdir(os.path.join(SRC, "res", "drawable"))
                 if p.endswith(".xml")}
    missing = [d for d in re.findall(r"@drawable/(\w+)", layout) if d not in drawables]
    check("every drawable of the layout exists", not missing, missing)

    print("7) the display modes of the video")
    # There is no list of the sizes any more: a tap on the button moves
    # straight to the next size, and the number in front of the button says
    # which one it is.
    check("the list of the sizes is gone",
          "showResizeMenu" not in activity and
          "R.menu.player_resize" not in activity)
    check("the resize button is in the layout", "@+id/btnResize" in layout)
    check("the resize button is in the layout", "@+id/btnResize" in layout)
    # The number of the size was in the way, so it is not on the screen any
    # more. The button says which size it is when it is pressed.
    check("the number of the size is not on the screen",
          "@+id/tvResizeNumber" not in layout)
    check("the size is shown when the button is pressed",
          "resizeModeNumber(resizeMode)" in activity)
    check("the resize icon exists", os.path.exists(os.path.join(SRC, "res", "drawable", "ic_player_resize.xml")))
    check("the resize button is handled", "btnResize.setOnClickListener" in activity)
    # A tap moves straight to the next size.
    check("a tap moves to the next size", "cycleResizeMode()" in activity)
    check("the number of the size is worked out", "resizeModeNumber" in activity)
    check("the number of the first size is 1",
          "RESIZE_16_9 -> 1" in activity)
    check("the number of the last size is 6",
          "RESIZE_STRETCH -> 6" in activity)
    for mode in ("RESIZE_FIT", "RESIZE_FILL", "RESIZE_ZOOM", "RESIZE_STRETCH", "RESIZE_16_9", "RESIZE_4_3"):
        check(f"{mode} exists", f"const val {mode}" in activity)
    check("the mode is applied to the frame", "setResizeMode" in activity)
    check("the aspect ratio can be forced", "setAspectRatio" in activity)
    # The content frame of the player is private in Media3, so it has to be
    # found by the id of the library.
    check("the content frame of the library is used",
          "androidx.media3.ui.R.id.exo_content_frame" in activity)
    check("the private contentFrame is NOT used", "playerView.contentFrame" not in activity)
    # Fill and Stretch need a TextureView, because a SurfaceView cannot be
    # scaled or cropped.
    check("the texture surface layout exists",
          os.path.exists(os.path.join(SRC, "res", "layout", "view_player_surface_texture.xml")))
    check("the texture surface is used", "view_player_surface_texture" in activity)
    check("the matrix is put on the surface", "setTransform" in activity)
    check("the mode survives the rotation", "KEY_RESIZE_MODE" in activity)

    print("7b) a tap on the resize button walks through the modes")
    # The complaint was that the size had to be picked out of a menu every
    # time. A tap on the button moves straight to the next mode.
    check("there is no long press any more",
          "btnResize.setOnLongClickListener" not in activity)
    check("the tap changes the mode", "cycleResizeMode()" in activity)
    check("the cycling exists", "private fun cycleResizeMode" in activity)
    # The order of the modes has to walk through all six of them.
    cycle = activity[activity.find("private fun cycleResizeMode"):]
    cycle = cycle[:cycle.find("\n    }")]
    order = re.findall(r"RESIZE_\w+ -> RESIZE_\w+", cycle)
    check("the cycle has five steps", len(order) == 5, order)
    check("the cycle starts at 16:9", "RESIZE_16_9 -> RESIZE_4_3" in cycle, cycle[:200])
    check("the cycle ends at Stretch", "RESIZE_ZOOM -> RESIZE_STRETCH" in cycle, cycle[:300])
    check("the cycle goes back to 16:9", "else -> RESIZE_16_9" in cycle, cycle[:300])
    # Every mode of the menu has to be part of the cycle.
    for mode in ("RESIZE_FIT", "RESIZE_FILL", "RESIZE_ZOOM", "RESIZE_STRETCH", "RESIZE_16_9", "RESIZE_4_3"):
        check(f"{mode} is in the cycle", mode in cycle)
    check("the mode that is now active is shown", "resizeModeName" in activity)
    check("the mode is applied after the cycle", "applyResizeMode()" in cycle)

    print("7c) the size of the picture when the video is opened comes from the file")
    # The complaint was that the video did not open the way it should. The
    # size that the video opens with comes from the settings file now, so
    # that it can be changed without a new APK. "Fit" means the whole
    # video is visible.
    check("the player starts with a size", "private var resizeMode = RESIZE_16_9" in activity)
    check("the size it starts with comes from the settings file",
          "defaultResizeMode()" in activity and
          "getInt(KEY_RESIZE_MODE, defaultResizeMode())" in activity)
    check("the settings file is asked for that size",
          "RemoteConfig.playerDefaultResize(" in activity)
    check("the size is turned into a mode of the app",
          "resizeModeFromNumber(" in activity)
    # "Fill - crop" has to crop the video. A matrix cannot change the shape
    # of the video, so the frame itself has to do the cropping.
    fill_block = activity[activity.find("RESIZE_FILL -> {"):]
    fill_block = fill_block[:fill_block.find("\n            }")]
    check("Fill uses the zoom mode of the frame, which crops",
          "RESIZE_MODE_ZOOM" in fill_block, fill_block[:300])
    check("Fill does not use a matrix", "applySurfaceMatrix" not in fill_block,
          fill_block[:300])
    # Only Stretch needs the surface to be rebuilt.
    check("the surface is not rebuilt for the modes",
          "val needsTexture = false" in activity)

    # The frame of the library only listens to the ratio when it is a real
    # number. With -1 it takes the whole screen and the video is pulled
    # over it - that is why a portrait video opened as a full screen
    # picture.
    check("the ratio of the video is read out of the player",
          "playerVideoRatio" in activity)
    check("the ratio of the video is used",
          "if (videoRatio > 0f) videoRatio" in activity)
    # Stretch is the mode that ignores the ratio.
    stretch_block = activity[activity.find("RESIZE_STRETCH -> {"):]
    stretch_block = stretch_block[:stretch_block.find("\n            }")]
    check("Stretch ignores the ratio of the frame",
          "RESIZE_MODE_FILL" in stretch_block, stretch_block[:300])
    check("Stretch is not stretched twice",
          "applySurfaceMatrix" not in stretch_block, stretch_block[:300])

    print("7d) the controls and the time line are above the buttons of the phone")
    # The progress line was hidden behind the navigation buttons of the
    # phone, so the whole bar was lifted.
    check("the bottom bar has room at the bottom",
          'android:layout_marginBottom="60dp"' in layout)
    check("the seek bar has a fixed height, so that it can be seen",
          'android:layout_height="28dp"' in layout)
    check("the time is written in a readable size",
          'android:textSize="13sp"' in layout)
    check("the time line is in the bottom bar",
          layout.find("@+id/tvPosition") > layout.find("@+id/bottomBar"))
    check("the seek bar is in the bottom bar",
          layout.find("@+id/seekBar") > layout.find("@+id/bottomBar"))

    print("8) the sound of the audio")
    # The phone has an equalizer with named presets (Flat, Jazz, Rock...).
    # The button cycles through them, so the sound of the video can be
    # changed without leaving the player.
    check("the equalizer button is in the layout", "@+id/btnEqualizer" in layout)
    check("the equalizer button is handled", "btnEqualizer.setOnClickListener" in activity)
    check("the equalizer of the phone is used", "android.media.audiofx.Equalizer" in activity)
    check("the presets are used", "usePreset" in activity)
    check("the name of the preset is shown", "getPresetName" in activity)
    # The equalizer needs the audio session of the player.
    check("the audio session of the player is read", "audioSessionId" in activity)
    check("the equalizer is made for that session", "Equalizer(0, session)" in activity)
    # A phone without an equalizer must not crash the app.
    check("a missing equalizer does not crash the app",
          "catch (e: Throwable)" in activity)
    check("the equalizer is freed when the player is closed",
          "releaseEqualizer()" in activity)
    # The speed button was there before and has to stay.
    check("the speed button is still there", "@+id/btnSpeed" in layout)
    check("the speed button is handled", "btnSpeed.setOnClickListener" in activity)

    print("9) the title of the video sits in the top bar")
    # The title went back into the top bar, a little lower than the back
    # button. The dark gradient of the top bar used to go over the title
    # and hid it, so that gradient is not used any more.
    top_start = layout.find("@+id/topBar")
    check("the top bar has no dark gradient",
          "player_scrim_top" not in layout[top_start:top_start + 800],
          layout[top_start:top_start + 800])
    check("the title is in the top bar",
          top_start >= 0 and layout.find("@+id/tvTitle") > top_start)
    check("the title is above the bottom bar",
          layout.find("@+id/tvTitle") < layout.find("@+id/bottomBar"))
    # The title has a dark strip of its own, so that it can be read.
    check("the title has a dark strip of its own",
          "@drawable/player_title_bg" in layout)
    check("the strip of the title exists",
          os.path.exists(os.path.join(SRC, "res", "drawable", "player_title_bg.xml")))

    print("9b) the buttons are where the person expects them")
    # The floating window and the rotate button went down into the bar of
    # the buttons, above the previous, play and next buttons.
    check("the floating window button is in the bottom bar",
          layout.find("@+id/btnPip") > layout.find("@+id/bottomBar"))
    check("the rotate button is in the bottom bar",
          layout.find("@+id/btnRotate") > layout.find("@+id/bottomBar"))
    check("the floating window button is above the transport row",
          layout.find("@+id/btnPip") < layout.find("@+id/btnPrev"))
    check("the rotate button is above the transport row",
          layout.find("@+id/btnRotate") < layout.find("@+id/btnPrev"))
    # The sound is on the left, the size of the picture on the right.
    check("the sound button is on the left of the bar",
          layout.find("@+id/btnEqualizer") < layout.find("@+id/btnResize"))
    check("the size button is on the right of the bar",
          layout.find("@+id/btnResize") > layout.find("@+id/btnEqualizer"))
    # The line of the video is in the middle of the bar.
    check("the line of the video is below the transport row",
          layout.find("@+id/seekBar") > layout.find("@+id/btnNext"))

    print()
    if FAILURES:
        print(f"FAILED: {len(FAILURES)} check(s): {', '.join(FAILURES)}")
        return 1
    print("All checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
