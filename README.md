# DuoScreen

A two-screen Game Boy Advance player for dual-screen Android handhelds such as the AYN Thor.
The game runs on the top screen; the bottom screen shows a live companion panel:

- **Field:** party HP, PP, level and Djinn, plus touch buttons for the Psynergy, Djinn, Items and Status menus, L/R shortcuts, fast forward and quick save/load.
- **Enemies:** listed top to bottom as they stand left to right, with their pictures (read from the running game). Tap one for its stats, elemental power and resistance, buffs and ailments, moves, items and rewards.
- **Psynergy:** the Psynergy button lists every party member's field Psynergy with its icon (names and icons read from your ROM); tap one to use it. Customize lets you drag them into your own order, hide some, reorder the heroes, switch to square icon buttons, and put the heroes' portraits or your own pictures behind them.
- **Battle:** the panel switches here by itself when a battle starts, and back to whatever was open when it ends. It shows every fighter's agility and place in the turn order (predicted from agility while you pick commands, locked in once the round starts), enemy HP and elemental weakness. Enemy info can be switched off.
- **The game's own look:** the panel uses the menu lettering and window colours of the game you're playing. Both are read from your ROM and the running game on the device; none of it is in this repository. Change the window colour in the game's settings and the panel follows.
- **Buttons you can feel:** the panel's buttons sink in while touched, with a short vibration (off, light or strong on the Controls tab).
- **World map (The Lost Age):** opens by itself when you step outside and follows your position, with every place marked. Pinch to zoom, drag to look around, double-tap to zoom in on a spot or back out. The picture is drawn from the ROM on the device.
- **Menus and the intro:** a menu opened on the world map keeps the map around it. The intro, title and file menus have nothing to extend, so they fill the height of the screen.
- **Game size:** four sizes on the top screen; Small is about as big as the game looks on the Thor's bottom screen.
- **Widescreen:** fills the space around the game with more of the scene, in towns, dungeons, battles and on the world map. The extra parts are drawn from the room data and artwork the game already keeps in memory; the original 240x160 picture is untouched.
- **No slowdown:** runs the game's processor four times faster while screen, sound and timers keep their normal pace.
- **Games:** keeps several games, each with its own save and save states.
- **Screens:** swap the game and panel between the top and bottom screens, or turn the panel off to use another app on the bottom screen while you play (L3 toggles the panel, R3 swaps, Back also brings the panel back).
- **Golden Sun 1 clear-data transfer:** runs your Golden Sun 1 on the other screen, joined to The Lost Age by a virtual link cable, so you can use the games' own cable transfer instead of typing a password.
- **Settings (bottom screen):** six save-state slots with a picture of where you saved, importing and exporting battery saves (.sav/.srm, the same format RetroArch uses), per-button control mapping with turbo, and fast forward at 1.5×, 2×, 3×, 4×, 6×, 8× or as fast as the device can go, with a live speed readout.

The panel supports Golden Sun and Golden Sun: The Lost Age (US) and hacks built on them. The Lost Age side was
tested against a real ROM; the Golden Sun side uses published addresses and finds the menu addresses itself.
Other GBA games play without the panel's party and battle info.
Emulation uses the open-source [mGBA](https://github.com/mgba-emu/mgba) core, fetched at build time.

## Using it

1. On your handheld, open the Releases page of this repository and tap `DuoScreen.apk` under the latest build.
2. Open DuoScreen and pick your own `.gba` file. It's copied into the app's private storage.
3. In-game saves go to the app's storage automatically.

Frontends (such as Cocoon) can open a game directly: package `com.fmelki.duoscreen`, activity `.MainActivity`,
action `VIEW`, with the game's content URI as the data. A `.zip` holding one `.gba` works too.

Default controls: right face button = A, bottom = B, L1/R1 = L/R, Start/Select, d-pad or left stick.
Hold R2 to fast forward.

Every button on the controller can be changed under Settings → Controls on the bottom screen:
tap a button (or press it on the controller), then pick what it does. Options include the GBA
buttons, turbo A/B/L/R/Start/Select, fast forward (hold or on/off), quick save, quick load, and
shortcuts to the Psynergy, Djinn, Items and Status menus. Several buttons can do the same thing,
and turbo speed is adjustable. Stick directions and any extra buttons you press can be mapped too.

No game files are included in this repository.
