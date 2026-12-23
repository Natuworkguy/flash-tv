# Flash for Google TV

"Hey Flash" on the TV. It listens all the time; when it hears you, a warm
glow rises along the bottom of the screen over whatever is playing, with
Flash's spark, your voice as a line of bars, and **BACK to stop**. What
you say shows as you say it, and Flash's answer is shown and spoken in
Flash's own voice. Then it goes back to listening. When Flash on the
computer has no voice to give (its voice isn't set up there, or it
fails), the TV says the answer in its own voice instead. With Developer
tools on, the TV's log on Flash's TV page says why.

It's a small Android TV app that talks to Flash on your computer, the same
way the watch does: the hearing (the wake word and the words) happens in
Flash, so nothing runs in the cloud that Flash doesn't already use.

## Getting adb

adb is Google's small command-line tool for talking to Android devices,
the TV included. It comes in Google's *SDK Platform Tools*:

- **Mac:** `brew install android-platform-tools` (with Homebrew), or
  download Platform Tools for Mac from
  https://developer.android.com/tools/releases/platform-tools, unzip it,
  and run `./adb` from inside the `platform-tools` folder.
- **Windows:** `winget install Google.PlatformTools`, or download
  Platform Tools for Windows from the same page, unzip it, and run
  `adb.exe` from inside the `platform-tools` folder (in PowerShell,
  `.\adb`).
- **Linux:** `sudo apt install adb` (Debian, Ubuntu), `sudo dnf install
  android-tools` (Fedora), or the Linux download from the same page.

Check it works with `adb version`.

## Install

1. **Get the APK.** Each push builds one: Actions, the latest run,
   `flash-tv` under Artifacts. Or build it on your own computer (Mac with
   Homebrew, or Linux), which installs what it needs the first time:

   ```sh
   scripts/build-apk.sh        # makes flash-tv.apk in the repo's folder
   ```
2. **Put it on the TV.** On the TV: Settings, System, About, press
   *Android TV OS build* seven times to turn on developer options; then
   Settings, System, Developer options, turn on *USB debugging*. That is
   enough: Google TV listens for adb on the Wi-Fi too. Find the TV's
   address (Settings, Network & Internet, your network), then from a
   computer on the same Wi-Fi:

   ```sh
   adb connect <tv's address>:5555      # the TV asks "Allow USB debugging?": Always allow, OK
   adb install -r flash-tv.apk
   # let its glow show over other apps (Google TV hides this setting):
   adb shell appops set dev.flashproject.tv SYSTEM_ALERT_WINDOW allow
   ```

   If `adb connect` is refused, newer Google TV builds call it *Wireless
   debugging* (in Developer options): turn it on, choose *Pair device with
   pairing code*, and run `adb pair <address>:<port>` with the port and
   code it shows, then `adb connect` with the port on the main screen.

   If it says `failed to authenticate`, the TV is waiting for you to allow
   this computer. Watch the TV's screen while you connect; the box can be
   behind whatever is playing, or gone after a few seconds.

   ```sh
   adb disconnect <tv's address>:5555
   adb connect <tv's address>:5555      # now choose Always allow, then Allow on the TV
   adb devices                          # "device" means it worked; "unauthorized" means not yet
   ```

   No box at all, or you chose Deny once: in Developer options choose
   *Revoke USB debugging authorizations*, turn USB debugging off and on,
   then `adb kill-server` and connect again. Still nothing: the computer's
   key may be bad, so move `~/.android/adbkey` and `~/.android/adbkey.pub`
   aside, connect again, and allow the new key on the TV. Some TVs only
   take a new key after being turned off and on.

   No computer: sideload it with the Downloader app, then look for Flash
   under Settings, Apps, Special app access, *Display over other apps*
   (some Google TV builds have it, some don't).

3. **Pair.** Open **Flash** on the TV. In Flash on the computer, open
   **Watch** in the sidebar: it shows the address and a six digit code.
   Type both, and allow the microphone.

### Choose the remote's voice assistant

On the TV, open **Flash → Settings → TV → Voice assistant** and confirm
Flash in Android's default-assistant prompt. If an earlier version changed
the voice interaction setting without selecting the Android assistant role,
the row says **Finish Flash setup**. Confirming the role registers Flash
as the default assistant for future restarts. You do not need a secure-settings
ADB grant. To switch back to Google, select **Voice assistant** again and
choose Google in Android's settings.

Some TV firmware does not offer third-party default assistants, or reserves
the voice button for its own assistant. Flash cannot override that system
choice. On these TVs, use Talk or Hey Flash instead. If the button still
goes back to Google after a full restart, re-open the setting to check
whether Android still recognizes Flash as default.

### Start with the TV

After pairing, Flash starts listening after a full TV restart when **Button +
Hey Flash** is selected and microphone access and **Display over
other apps** are allowed. Open Flash once after installing it. At boot,
Flash briefly opens its home screen, starts listening while the screen
is visible, then closes it once the listening service has started. It
also does this after an app update. Remote-only mode stays remote-only.

This is Android TV / Google TV, not a replacement TV launcher. Waking
from standby is not a full restart and sends no boot event; an existing
listening service stays running. If the TV stopped it, open Flash again.
Force-stopping Flash prevents automatic startup until you open it again.
Some TVs also require allowing startup in their own app or power settings.

Android restricts background microphone access. Flash does not try to
start a background microphone service if opening its screen is blocked.
If it does not start, open Flash, check the microphone permission and the
overlay grant above, then check the TV's startup restrictions. Startup
waits until normal boot completes, when pairing settings are available.
See Android's [background activity rules](https://developer.android.com/guide/components/activities/background-starts)
and [microphone service restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start).

To pair it with another computer, choose **Change computer** in Settings,
**Connection**; it asks first, and Cancel is picked until you move to
Change computer.

## What's on the TV

Flash knows when it's asked on the TV, so "turn it down" turns down this
TV, not the computer or the music, and "what is this movie about?" means
what's on the screen. As you speak, before the glow comes up, the TV sends
Flash a small picture of its screen, what's in front and what's playing.
Flash's model sees the picture and goes by it; a model that can't see
pictures gets the words on the screen instead. Flash's own screen is
never sent. Turn it off under Settings, **See the screen**.

- The picture and the words need **Flash TV controls** on (Android
  settings, Accessibility). The picture needs Android 11 or later. Apps
  that protect their video, like most paid streaming apps, come out black
  in it, so Flash goes by what's playing and the words instead. Without
  the picture, Flash gets the words.
- When a picture is taken while Flash is already talking with you, the
  glow hides for a moment so it isn't in the picture.
- What's playing needs notification access for Flash. Settings, **Let
  Flash see what's playing** opens Android's page for it; a TV without one
  takes it from a computer:

  ```sh
  adb shell cmd notification allow_listener dev.flashproject.tv/dev.flashproject.tv.NowPlayingListener
  ```

- With more than one TV, the remote's presses go to the TV you spoke to.

## TV control

Settings, **TV**, **TV control** is a slider with three stops, and the
words under it say what each allows. It needs **Flash TV controls** on
(Android settings, Accessibility) for anything but Off.

- **Off:** Flash can't press anything on the TV. It still answers you.
- **Basic:** volume, mute, play/pause, Home, Back, notifications, and
  putting the TV to sleep.
- **Advanced:** everything in Basic, and Flash uses the TV for you: it
  moves around, opens apps, searches in them, selects things, types in
  boxes and skips through what's playing, seeing a picture of the screen
  after each step to find its way. Say "open YouTube and find cat videos"
  and it goes there. Advanced needs **See the screen** on; turning See the
  screen off puts TV control back to Basic.

At Advanced Flash never selects anything that would buy, rent, pay or
subscribe, or reset, erase or uninstall, and never types in a password
box: those stay yours. Asked from the computer with more than one TV at
Advanced, it asks you to say it on the TV you mean.

## Talking to it

While Flash listens and answers, whatever is playing on the TV pauses,
and it plays on once Flash is done. Asking Flash to pause or play while
it talks is kept for after.

Settings, **Voice**, **After Flash answers** sets what a press of the
remote's voice button (or Talk) does once Flash has answered:

- **Stop listening:** a press asks one thing.
- **Keep listening:** Flash listens again after each answer, so you can
  keep talking. Each press starts a new chat, and the rest of that talk
  stays in it. It stops when you say nothing, or when Flash starts
  something playing. Hey Flash always asks one thing.

**Chat**, at the top of Flash's home screen on the TV, shows what you
have asked on this TV and what Flash answered, as bubbles.

## Debugging from the computer

Flash's TV extension adds a **TV** page to Flash's sidebar for testing the
TV from the computer. Install it once on the computer:

```sh
flash install github@Natuworkguy/flash-tv
```

The TV only lets the computer in when you allow it: open **Flash** on the
TV and choose **Debugging from the computer** so it says on. The TV page
in Flash then shows, live:

- what the TV is doing: listening for Hey Flash, hearing you, thinking,
  speaking
- which microphone it uses, and how loud it hears the room
- whether it may draw the glow over other apps
- what it last heard, what it last answered, what it last saw on its
  screen, and the last thing that went wrong
- its log

From there you can also:

- show the glow in each of its modes with your own words, and wave its bars
- wake the TV as if you'd said Hey Flash
- make it say something, or ask it something as if spoken
- with TV control at Advanced, press its arrows and OK and see what is on
  its screen
- stop what it is doing, or restart its listening

Turn the switch off on the TV when you're done.

## Notes

- The TV's own far-field microphones are used when it lets an app have
  them; on a TV without any, a USB or Bluetooth microphone works.
- It's a foreground service, so Google TV shows it as running. Its
  notification is silent.
- Answers come back short and plain, as they do for anything said aloud
  to Flash.
