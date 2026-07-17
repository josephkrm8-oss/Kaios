# Kai IPTV

Packaged KaiOS IPTV player with M3U and Xtream Codes support.

## Controls

- Arrow keys: move through channels; adjust volume or seek during playback
- Enter: open an item; play or pause
- Soft Left / Backspace: back
- Soft Right: category filter; save the playing item
- 1 / 2 / 3 / 4: Live, Movies, Series, Saved
- `*`: focus search
- `#`: save or remove the selected item

## Provider support

- Remote M3U/M3U8 playlist URLs and local M3U files
- Xtream Codes `player_api.php` authentication
- Live TV, VOD, series, seasons, episodes, categories, search, and favorites
- Native HLS/TS/MP4 playback with an automatic `.m3u8` to `.ts` fallback for Xtream live streams
- Automatic restoration of the last M3U playlist or Xtream provider
- Back-swipe history for the player, categories, episodes, and library

Provider credentials are stored locally on the device. Stream codec support depends on the KaiOS/Gecko or Kai Runtime device. The runtime network bridge supports public Internet providers; private LAN provider APIs may be rejected.
