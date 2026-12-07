# RemoteButtons

A drop-in for Android TV apps: use the remote buttons a box keeps for itself (on a Formuler box, Guide and the three
programmable buttons). One Kotlin file, one small XML file, two strings and a manifest entry. Android 5 and later.

## How it works

Some boxes take certain buttons before any app sees them, often with an accessibility service of their own (Formuler's
remote mapper is one). Android gives every accessibility service that watches buttons each press, before it reaches the
app on screen. `RemoteButtonsService` is such a service: while your activity is attached, it hands each press to your
listener, and the ones you take go no further. It reads no screen content and no typing.

Tested on a Formuler Z11 Pro MAX with the IR1 remote, the service saw:

| Button | Key code |
| --- | --- |
| Guide | `KEYCODE_12` (228), not the standard `KEYCODE_GUIDE` |
| Programmable button 1 (··) | `KEYCODE_F1` (131) |
| Programmable button 2 | `KEYCODE_F2` (132) |
| Programmable button 3 | `KEYCODE_F3` (133) |

Other boxes and remotes send other codes: set `RemoteButtons.spy` to log every press and find out.

## Setup

1. Copy `RemoteButtons.kt` into your app (change its `package` line to suit).
2. Add `res/xml/remote_buttons.xml`:

   ```xml
   <?xml version="1.0" encoding="utf-8"?>
   <accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
       android:accessibilityFeedbackType="feedbackGeneric"
       android:accessibilityFlags="flagRequestFilterKeyEvents"
       android:canRequestFilterKeyEvents="true"
       android:canRetrieveWindowContent="false"
       android:description="@string/remote_buttons_description" />
   ```

3. Add the two strings to `res/values/strings.xml` (the label is what people see in Accessibility settings):

   ```xml
   <string name="remote_buttons_label">My App buttons</string>
   <string name="remote_buttons_description">Lets My App use remote buttons the box would otherwise keep, such as Guide, while My App is on screen. It sees button presses only, nothing on screen or typed.</string>
   ```

4. Add the service inside `<application>` in `AndroidManifest.xml`:

   ```xml
   <service
       android:name="remotebuttons.RemoteButtonsService"
       android:exported="true"
       android:label="@string/remote_buttons_label"
       android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
       <intent-filter>
           <action android:name="android.accessibilityservice.AccessibilityService" />
       </intent-filter>
       <meta-data android:name="android.accessibilityservice" android:resource="@xml/remote_buttons" />
   </service>
   ```

5. Attach in `onResume`, detach in `onPause`, and take only the buttons you need:

   ```kotlin
   override fun onResume() {
       super.onResume()
       RemoteButtons.attach(this) { e ->
           when (e.keyCode) {
               KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_12 -> { if (e.action == KeyEvent.ACTION_DOWN) openGuide(); true }
               KeyEvent.KEYCODE_F1 -> { if (e.action == KeyEvent.ACTION_DOWN) shortcutOne(); true }
               else -> false
           }
       }
       if (!RemoteButtons.isEnabled(this)) showHint("Switch on \"My App buttons\" in Settings > Accessibility for Guide")
   }

   override fun onPause() { RemoteButtons.detach(this); super.onPause() }
   ```

6. Tell people to switch it on once: Settings > Device Preferences > Accessibility > *My App buttons*.
   `RemoteButtons.openSettings(context)` opens that screen.

## Good to know

- **A shortcut set on the box still runs.** Every accessibility service gets each press, the box's own included, so if
  the box has a shortcut on a button, it fires as well. Clear it in the box's shortcut settings.
- **Take only the buttons you need.** Normal buttons (D-pad, OK, Back, channel, colours) already reach your activity;
  taking them here as well makes them arrive twice.
- **Home and power are never taken**, whatever the listener returns.
- **Some buttons can't be caught at all.** The TV-control buttons (Source and the like) send the TV's own infrared
  codes, which the box never turns into key presses.
- **Google Play** limits apps that use the accessibility service for things other than accessibility. This is fine
  for apps installed directly on a box; an app published on Play needs to explain its use in the Play Console.
