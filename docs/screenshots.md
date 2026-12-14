# The screenshots

The six frames are genuine captures of the app on a television, with the
now-playing **content** replaced: the cover is `art/covers/02-spectrum.png`,
original artwork under this repository's MIT licence, and the track, artist,
album and genre metadata are placeholders naming the station's own
programming.

Replacement text is kept short enough to fit the space the original occupied,
so nothing is clipped, and the erased background is reconstructed by fitting a
smooth surface to the surrounding pixels rather than patched over — there are
no blocks, seams or leftover ghosting to spot.

They previously showed a commercially released single with its real cover,
title, artist, album and genre tags. That reproduced artwork this repository
has no licence to, and presented the app as a way to hear commercial music —
which is not what it is for, and is the likeliest thing to have failed
Amazon's content review.

The three station-list frames (`01`–`03`, retaken for 1.6.0) needed no
retouching: they come from a test build that reports the same placeholder
track, artist, album, host and cover in place of what the station's API
returned, so the app itself drew them. The interface code is the release
code. The three player frames (`04`–`06`) are the older retouched captures;
the station's player hasn't changed since.

## What was and was not changed

Only content was substituted. No part of the interface, layout, control or
capability was altered, added or invented: what the frames show the app doing
is what the app does. Placeholder content in store screenshots is ordinary
practice — the app displays whatever the connected station provides, so no one
track is more representative than another — but the substitution is recorded
here so the position can be stated plainly if a store ever asks.

## Replacing them

Best is a fresh capture against a station playing material its operator holds
the rights to: original programming, a talk or mix show, or explicitly
licensed or public-domain music. Then nothing needs substituting at all.

If a frame would show a record sleeve you did not make and cannot license, it
is the wrong frame.

Capture at **1920×1080** on a real television.

| File | What it shows |
| --- | --- |
| `01-picker-light.png` | The picker in its light theme, a station tuned, now-playing panel filled |
| `02-picker-dark.png` | The same picker in dark theme |
| `03-settings.png` | The Settings page |
| `04-player.png` | The station's player, D-pad focus ring visible |
| `05-request.png` | The request drawer, opened by remote |
| `06-keyboard.png` | The on-screen keyboard over the request slip |

## Where they go

- `store/amazon/screenshots/` and `store/play/screenshots/` — the same six
  PNGs; both stores take an identical set.
- `docs/` — the same frames as JPG (`picker-light.jpg`, `picker-dark.jpg`,
  `settings.jpg`, `player.jpg`, `request.jpg`, `keyboard.jpg`) for the
  README table.

Screenshots must be genuine captures of the running app. Do not mock the
interface up or invent a control that does not exist.
