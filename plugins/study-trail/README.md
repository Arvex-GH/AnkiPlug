# Study Trail

A small, low-pressure review RPG for AnkiPlug. It borrows the broad idea of giving review sessions a sense of progress, then keeps the rules deliberately simple.

- **8 XP for every answer.** Again, Hard, Good, and Easy all count the same; the aim is to reward doing the review, not speed or a particular button.
- **A daily target of 20 reviews.** Reach it for a one-time 32 XP bonus. Missing it costs nothing.
- **Levels** start at 120 XP; each next level takes 30 more XP than the last.
- **A rolling seven-day rhythm** counts the days you studied, without breaking a streak when life gets busy.
- A short status appears when a review session starts, every five answers, and when you reach the target or a new level. The plugin manager also shows your current progress; use **Run test hook** to see the full status any time.

There are no timers, speed bonuses, lost points, random drops, network requests, or AI features. Progress stays on-device. Uninstalling the plugin clears its saved progress.

## Install

Requires **AnkiPlug 2.25.4 or newer** for the plugin's small, namespaced storage API.

1. Open **Settings → Advanced → Plugins → Manage plugins**.
2. Choose **Install plugin package (.zip)** and select `Study-Trail-1.0.0.zip`.
3. Turn on **Enable plugins**, then enable Study Trail in its plugin card.
4. Start a review. To check progress later, open the plugin manager or tap **Run test hook**.

The plugin source and this README are included in the ZIP. `LICENSE` contains the GPL-3.0-or-later terms.

## Inspiration

The general review-progress idea was prompted by [Anki Quest](https://github.com/2ndStorm/anki-quest). Study Trail is an independent AnkiPlug implementation; it does not include that add-on's code, art, sounds, fonts, or themes.
