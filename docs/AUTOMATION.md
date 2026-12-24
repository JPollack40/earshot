# Earshot automation recipes (Home Assistant, Tasker, NFC)

Everything here uses features Earshot already has. You don't need a plugin, an account or a key.
The app's package name is **`com.jpollack.earshot`**. Some tools ask for it.

## What other apps can use

| What | How | Asks first? |
|---|---|---|
| Play, pause, skip | Earshot's **media session** (the same one the lock screen, earbuds and Android Auto use). **Next and previous skip by time.** They don't change episode: next jumps forward and previous jumps back, by the skip lengths set in Settings > Playback (or the podcast's own lengths). | No |
| Carry on playing | `earshot://play` (opens Earshot and resumes; with nothing loaded, it plays the top of the queue) | No |
| Open the queue | `earshot://queue` | No |
| Play one episode, from a time | `earshot://episode/<episode id>?t=<time>`. The time can be `754` (seconds), `12:34`, `1:02:03` or `1h2m3s`. | No |
| Add a show or episode | `earshot://add?url=<link>`. The link can be an Apple Podcasts, Overcast, Castro, Pocket Casts, Podcast Index or Spotify link, or a feed address. | **Yes**, a confirm sheet |
| Queue an episode | `earshot://queue?url=<episode link>` or `earshot://queue?episode=<episode id>` | **Yes** |
| Subscribe buttons on websites | `pcast:`, `itpc:`, `feed:` and `podcast:` links | **Yes** |
| OPML files | Open the file from Files, Gmail or Drive and pick Earshot | **Yes**, it shows the count |
| Quick Settings tile | Pull down twice > edit (pencil) > drag **Earshot** in. Tap it to play or pause. | No |
| Resume shortcut | Long-press the Earshot icon > **Resume**. You can also drag it to the home screen. Samsung Modes and Routines can open it. | No |
| Voice | "Hey Google, play Hard Fork on Earshot" | No |

Notes:
- Every `earshot://` link opens Earshot on screen. That's on purpose: Android 17 silences audio that a
  background app starts from a broadcast, but audio started from an app on screen is allowed.
- In `url=`, the link can be pasted as it is (`earshot://add?url=https://podcasts.apple.com/us/podcast/hard-fork/id1528594034`).
  Escaped is fine too (`https%3A%2F%2F...`). Put `url=` last.
- Episode ids are Earshot's own and are the same on the phone and on the web. Earshot doesn't show
  them yet, so `earshot://episode/...` is mainly for tools that build links. For everyday use, use
  `earshot://play` or a podcast app link with `earshot://queue?url=`.
- Spotify links don't include the podcast's feed. Earshot looks for a show with the same name and
  asks you to confirm. If it can't find one, it offers a search.

## Home Assistant (Companion app on the phone)

These use the Companion app's **notification commands**, sent to the phone's `notify.mobile_app_<phone>`
service (Developer tools > Actions, or inside an automation).

**Pause Earshot when the doorbell rings**

```yaml
alias: Pause Earshot at the door
triggers:
  - trigger: state
    entity_id: binary_sensor.front_doorbell   # your doorbell
    to: "on"
actions:
  - action: notify.mobile_app_your_phone       # your phone's notify service
    data:
      message: command_media
      data:
        media_command: pause
        media_package_name: com.jpollack.earshot
```

`media_command` can also be `play`, `play_pause`, `stop`, `next` (skips forward by time) or `previous`
(skips back by time).

**Carry on playing when you get home (opens Earshot)**

```yaml
actions:
  - action: notify.mobile_app_your_phone
    data:
      message: command_activity
      data:
        intent_action: android.intent.action.VIEW
        intent_uri: earshot://play
```

To open the queue instead, use `intent_uri: earshot://queue`.

**See what's playing.** Turn on the Companion app's **Media session** sensor (Companion app >
Settings > Manage sensors > Media session). It shows Earshot's title and state, so an automation can
check `com.jpollack.earshot` is playing before it pauses.

## Tasker

- **Pause or play**: Action > Media > **Media Control**. Set Cmd to Pause (or Play, or Toggle Pause),
  tick **Use Notification If Available**, and set App to Earshot.
- **Skip 30 seconds forward**: Media Control, Cmd **Next** (Earshot's next skips by time).
- **Resume (opens Earshot)**: Action > System > **Send Intent**. Set Action to `android.intent.action.VIEW`,
  Data to `earshot://play` and Target to **Activity**. Or use Action > Net > **Browse URL** with `earshot://play`.
- **Add a show from a link**: Send Intent with Data `earshot://add?url=%link` (`%link` is a Tasker
  variable holding the link). Earshot shows the confirm sheet.
- **Example profile: car Bluetooth disconnects > pause.** Profile: State > Net > BT Connected (your car),
  inverted. Task: Media Control > Pause > Earshot.

## NFC tags and QR codes

- **NFC**: write a URI record of `earshot://play` with an app such as NFC Tools. Tapping the tag opens
  Earshot and resumes. A sticker by the bed could hold `earshot://queue`.
- **QR**: make a QR code of `earshot://add?url=https://podcasts.apple.com/us/podcast/hard-fork/id1528594034`
  to share a show. Whether the camera opens it depends on the camera app. Samsung's camera offers to
  open links it recognises.

## Testing a link from a computer

With the phone connected over adb (Windows PowerShell on the VM):

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" shell am start -a android.intent.action.VIEW -d "earshot://play"
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" shell am start -a android.intent.action.VIEW -d "earshot://queue"
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" shell am start -a android.intent.action.VIEW -d "'earshot://add?url=https://podcasts.apple.com/us/podcast/hard-fork/id1528594034'"
```

Keep the inner single quotes on any link with `?` or `&`. Without them, the phone's shell cuts the link short.
