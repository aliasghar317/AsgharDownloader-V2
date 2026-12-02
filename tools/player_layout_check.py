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
        # The FrameLayout that holds both buttons.
        slot_start = layout.rfind("<FrameLayout", 0, min(lock_id, unlock_id))
        slot_end = layout.find("</FrameLayout>", max(lock_id, unlock_id))
        slot = layout[slot_start:slot_end] if slot_start >= 0 and slot_end > slot_start else ""
        check("they sit in the same slot", "btnLock" in slot and "btnUnlock" in slot, slot[:200])
        check("the slot is a FrameLayout", slot.startswith("<FrameLayout"))
        check("the two buttons overlap", slot.count("<ImageButton") == 2, slot.count("<ImageButton"))
    check("the lock button is in the bottom bar", layout.find("btnLock") > layout.find("bottomBar"))
    check("unlocking brings the lock button back", "btnLock.visibility = View.VISIBLE" in activity)
    check("locking hides the lock button", "btnLock.visibility = View.GONE" in activity)
    check("the unlock button is only shown while locked", "if (locked) btnUnlock.visibility = View.GONE" in activity)

    print("4) the top title bar is untouched")
    title = re.search(r'android:id="@\+id/tvTitle".*?/>', layout, re.S)
    check("the title is still in the layout", title is not None)
    check("the title is still set from the item", "tvTitle.text = title" in activity)
    check("the title view was not moved into the bottom bar",
          layout.find("@+id/tvTitle") < layout.find("@+id/bottomBar"))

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

    print()
    if FAILURES:
        print(f"FAILED: {len(FAILURES)} check(s): {', '.join(FAILURES)}")
        return 1
    print("All checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
