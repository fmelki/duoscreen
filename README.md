# DuoScreen

A two-screen Game Boy Advance player for dual-screen Android handhelds such as the AYN Thor.
The game runs on the top screen; the bottom screen shows a live companion panel:

- **Field:** party HP, PP, level and Djinn, plus touch buttons for the Psynergy, Djinn, Items and Status menus, L/R shortcuts, fast forward and quick save/load.
- **Battle:** every fighter's agility and place in the turn order (predicted from agility while you pick commands, locked in once the round starts), enemy HP and elemental weakness. Enemy info can be switched off.
- **Settings (bottom screen):** six save-state slots with a picture of where you saved, remappable controls, and fast forward at 1.5×, 2×, 3×, 4×, 6×, 8× or as fast as the device can go, with a live speed readout.

The memory map is tuned for Golden Sun: The Lost Age (US) and hacks built on it.
Emulation uses the open-source [mGBA](https://github.com/mgba-emu/mgba) core, fetched at build time.

## Using it

1. On your handheld, open the Releases page of this repository and tap `DuoScreen.apk` under the latest build.
2. Open DuoScreen and pick your own `.gba` file. It's copied into the app's private storage.
3. In-game saves go to the app's storage automatically.

Default controls: right face button = A, bottom = B, L1/R1 = L/R, Start/Select, d-pad or left stick.
Hold R2 to fast forward. Change any of these, or add buttons for fast-forward toggle, quick save
and quick load, under Settings → Controls on the bottom screen.

No game files are included in this repository.
