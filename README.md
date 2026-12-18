# RemoteDeck

RemoteDeck is an Android remote and a Windows tray receiver for media playback, files, browser, windows, pointer, and keyboard control over a trusted local network.

## Requirements

- Windows 10 or 11 with Node.js 18 or newer.
- Android phone on the same Wi-Fi or local network as the Windows PC.
- Android SDK installed to build the APK. No .NET SDK is required.

## Install and pair

1. Run `setup.bat` and choose **1. Install and start**. This installs the Node dependency and creates Desktop, Start menu, and sign-in Startup shortcuts. The receiver runs in the system tray without an open terminal.
2. Right-click the RemoteDeck tray icon and choose **Set / change phone passcode**. A browser page opens on `127.0.0.1`; set a passcode of 4–8 ASCII digits.
3. Install and open the Android app. Tap **Find laptops**, select this PC, enter the passcode, and connect.
4. Keep the phone and PC on the same private Wi-Fi. Allow the receiver through Windows Firewall on the **Private** profile only.

The tray menu can open the local passcode setup page or remote, restart the listener, or exit. Paired phones keep a unique credential in Android Keystore; the receiver stores only its hash. Pairings remain valid for up to a year without use.

`setup.bat` also provides **Uninstall**, **Disable automatic startup only**, **Start the listener now**, and **Exit**. Disabling startup keeps the Desktop and Start menu shortcuts. Uninstall removes shortcuts and stops the receiver while leaving project files and the APK intact.

## Android APK

Build a debug APK with:

```bat
android\build-apk.bat
```

The APK is written to `android\app\build\outputs\apk\debug\app-debug.apk`. Android remembers the receiver address and TLS fingerprint and protects its pairing credential with Android Keystore. The app discovers receiver addresses by UDP broadcast, prefers the phone's subnet, and pins the receiver certificate before sending passcodes or control requests.

## Features

### Transfer

- **Browse PC Files**, **Send files to PC**, and **Send folder to PC** are available together. **Drives** is always available in the PC browser, including direct access to D: and other mounted drives. The PC share defaults to `Downloads\RemoteDeck Share`; use the expandable **Share folders and access** section to set the current PC folder as the default. Android asks you to choose a mobile shared folder for PC-to-phone copies.
- PC folders can be copied to the selected mobile share with **Save folder to phone**. Android folder selection preserves the chosen folder and subfolders when sending a complete folder to the PC.
- **Send files to PC** targets the default PC folder directly. Android's picker and the browser picker both support selecting multiple files; the transfer queue shows progress and speed, supports cancellation, and lets failed files be retried. On PC files, **Open in PC** uses the file's Windows default app; **Open in Phone** hands the file to an Android app. Photos, documents, archives, audio, and video are listed with type filters; photos can be previewed, audio/video streamed, and PC files starred or revisited from Recent. **Share folders and access** controls PC read/write access and whether PC files can be saved into the mobile share.
- Transfers use the existing paired, certificate-pinned HTTPS connection (no extra LAN port). Opening a PC file on Android uses a temporary loopback-only URL and a foreground service; the phone credential is never passed to the player. Large files stream without being loaded into app memory; uploads are limited to 20 GiB and will not overwrite a same-named PC file.

### Playback

- Play/pause, previous/next, 5-second and 30-second seeks, player volume and mute, and Windows system volume.
- Volume step buttons adjust by 5 points.
- **Player volume has an absolute slider.** MusicBee uses its Windows per-app audio session. K-Lite/MPC-HC uses its Web Interface for the player's own level and readout when enabled (*Options → Player → Web Interface → Listen on port 13579*); otherwise it uses the Windows per-app session. The slider is unavailable when Windows has no audio session for that player, such as exclusive/ASIO output without the MPC-HC web interface. Other players use Windows' per-app volume across all active audio outputs.
- Supported players: VLC, MusicBee, PotPlayer, K-Lite Codec Pack (MPC-HC), and Windows Media Player. Open/close player and fullscreen controls are available where supported.
- For an exact MPC-HC / K-Lite level, enable *Options → Player → Web Interface → Listen on port 13579* once. The 30-second seek repeats the player’s short-jump shortcut six times; configure that shortcut as 5 seconds in the player for an exact 30-second jump.

### Files and windows

- Browse drives, folders, and files from the phone. Media opens in the selected player; other files open in their Windows default app.
- Use Explorer arrow, Tab, Shift+Tab, Enter, and close controls while browsing.
- Control the active default-app window with arrows, Home/End, Page Up/Down, minimize, maximize, fullscreen, restore, and close.

### Apps

- The Apps page lists the programs and Store apps in the Windows Start menu, grouped A to Z. Type in the search box to filter (case and accent insensitive, several words in any order), tap an app to open it, or press Go/Enter on the keyboard to open the best match.
- The list is cached on the PC for five minutes; the reload button fetches it again. "Uninstall" shortcuts are hidden. The phone can only start apps that appear in the list.
- After an app opens, the Window page controls follow it automatically.

### Browser

- Open the Windows default browser, Edge, Chrome, Firefox, or Brave when installed.
- Enter a web address, search with Google, Bing, DuckDuckGo, or Yahoo, or open YouTube, Facebook, and Google with one tap.
- Browser controls include back/forward/reload/home, arrows, Page Up/Down, Tab/Shift+Tab, Enter, Escape, close tab, close browser, fullscreen, minimize, maximize, and restore.

### Mouse and keyboard

- The Mouse page has a large touchpad with the controls grouped below it: **Click** (left, double, right, drag), **Scroll** (up, down, Top = Ctrl+Home, Bottom = Ctrl+End) and **Zoom** (out, reset, in). The touchpad gestures: Tap to click, double-tap for a double click, and long-press for right click. Tap and then touch again and slide (or hold) to drag, for example a window's scroll bar. For precise drags use **Hold & drag**: place the pointer, tap the toggle, move the touchpad, then tap the toggle again to release. Two-finger swipes scroll. Pinch and Zoom buttons send Ctrl+wheel to the foreground app. A **Ctrl+Home** bar sits above the touchpad and a **Ctrl+End** bar below it, jumping the foreground app to the top or bottom. Reset reverses the zoom steps RemoteDeck sent to the same foreground window during the current listener session, avoiding app-specific reset shortcuts. Zoom only works in apps that implement Ctrl+wheel zoom; Windows has no universal app-content zoom command.
- The Keyboard page has a full-size layout with shifted punctuation and live Caps Lock, Num Lock, and Scroll Lock indicators. Swipe over the keyboard to scroll vertically and horizontally on phone displays.
- **Type with your phone's own keyboard:** tap the box at the top and type; every character (including Bengali, accents and emoji) is sent to the PC as you type, Backspace and autocorrect included, and Enter presses Enter. Click into the target field on the PC first (for YouTube search, press `/` or tap the search box with the Mouse page).
- **Typing into** shows which window currently receives the keys, and turns orange if it is a terminal or nothing. The **Browser** button brings the browser to the front.
- **Modifiers are one-shot:** tap Ctrl, Alt, Shift or Win once and it applies to the next key only and then releases. Double-tap to lock, tap again to release. An armed modifier is highlighted and shown above the keyboard, and clears itself after 10 seconds.
- **Keyboard size:** use −, +, Fit (fills the screen width), or pinch with two fingers. Tap the percentage to return to 100%. The size is remembered.
- **Quick keys** (Alt+Tab, Win+D, Win+S, copy/paste/undo, Alt+F4, Task Manager, …) sit in a scrollable row above the keyboard.
- **Test** next to *Typing into* checks that typing really reaches the PC and picks the delivery method that works (see Tools).
- Mouse and Keyboard pages link directly to each other. All control sections also provide quick links to them.

### Tools

- **Power:** lock, sleep, screen off, restart, shut down and cancel. Restart and shut down need a second tap and wait 15 seconds, so **Cancel** can stop them.
- **On this phone:** pointer speed, scroll speed, natural scrolling, vibrate on key taps, keep the screen on while using the touchpad, and reopening the last page.
- **Typing on the PC:** how keys and text are delivered. *Test and fix typing* opens a small window, tries every method (standard keys, compatibility keys, direct Unicode text, clipboard paste) and switches to what works on your PC. With *switch automatically* on, a method that Windows rejects falls back to the next one.
- **Help:** diagnostics (versions, helper mode, audio programs Windows can see, last typing error) and *Sign out other phones*.

### Appearance

- Switch between dark and light themes from the theme button.
- The Home page provides shortcuts to Playback, Files, Apps, Browser, Window, Mouse, and Keyboard.

## Configuration

The receiver uses these ports by default:

- **TCP 8765:** HTTPS receiver; allow inbound connections on the Windows **Private** firewall profile.
- **UDP 18768:** RemoteDeck local-network discovery; allow inbound UDP on the **Private** profile. This is separate from Readest's UDP 18767 so both receivers can run together.
- **TCP 8766:** passcode setup and local browser UI, bound to `127.0.0.1` only. Do not add a firewall rule for it.

Set `PORT` to change the HTTPS port; the loopback HTTP port defaults to `PORT + 1` and can be set with `SETUP_PORT`. Set `DISCOVERY_PORT` to change the UDP discovery port. The passcode setup listener validates its loopback Host and Origin and is not exposed to LAN clients.

After five incorrect pairing attempts from an address, pairing is locked for 60 seconds. Passcodes are stored as salted PBKDF2-HMAC-SHA256 hashes; paired credentials are stored as hashes on the receiver.

**Do not port-forward these ports, expose them through UPnP, or make the receiver reachable from the public internet.** Use only a trusted private network. The passcode and certificate pin protect pairing and transport, but they are not a reason to expose a Windows control receiver publicly.

## Troubleshooting

- If the phone cannot connect, confirm both devices are on the same Wi-Fi, allow inbound TCP 8765 and UDP 18768 through Windows Firewall on a private network, and make sure wireless client isolation is disabled. The loopback setup port is not a phone connection port.
- If the Apps list is empty or fails to load, reload it once; listing needs Windows 10 or 11.
- If the listener will not start, check `%LOCALAPPDATA%\RemoteMediaControl\listener-error.log`; "port already in use" means another copy is running.
- RemoteDeck finds a running browser by itself (the one in front, otherwise any open Brave, Chrome, Edge or Firefox window), so controls work even for a browser you opened by hand. If they stay unavailable, click the browser window on the PC once or use the **Bring to front** button.
- If keys do not appear where expected, check the **Typing into** line on the Keyboard page; a click on the target field on the PC is needed first.
- If player seeking differs from the expected jump, check the selected player’s keyboard shortcut settings.
- If a player shows − / + instead of a slider, Windows cannot read its own volume (exclusive/ASIO output). Switch the player's output to shared mode, or enable MPC-HC's web interface, for a slider.
- If typing does nothing: open **Tools → Test and fix typing**. If the test works but one app ignores typing, that app is probably running as administrator; the Keyboard page says so. Close it and reopen it normally, or start RemoteDeck as administrator.
- If a maximized player shrinks when you seek, update to 1.3.0 (earlier versions un-maximized it).

## For developers

The code is split by feature; see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Run all tests with `cd tests && npm install && cd .. && npm test`.

## Release history

See [CHANGELOG.md](CHANGELOG.md) for release notes.
