# AnkiPlug

AnkiPlug is a personal Android build based on **AnkiDroid**. The app UI, collection engine, scheduler, and everyday Anki workflows come from AnkiDroid rather than a reimplementation. This is the version I should have built first; the initial lightweight prototype has been replaced by the upstream Android app plus an optional JavaScript plugin manager.

## What you get

The app includes AnkiDroid's established Android experience and functionality: decks, card editing, review, FSRS scheduling, statistics, media, collection import/export, backups, and AnkiWeb sync, along with the rest of the upstream app.

Open **Settings → Advanced → Plugins** to enable plugins and manage installed packages. Plugin execution is off by default.

## Plugin compatibility

Anki Desktop add-ons are generally Python/Qt programs. They do not run unmodified on Android. AnkiPlug therefore supports small **AnkiPlug JavaScript packages** with a restricted API; it does not claim compatibility with desktop `.ankiaddon` packages.

A plugin zip contains `manifest.json` and its JavaScript entry file (default `main.js`):

```text
my-plugin.zip
├── manifest.json
└── main.js
```

Example manifest:

```json
{
  "id": "com.example.study-log",
  "name": "Study Log",
  "version": "1.0.0",
  "description": "Logs review events.",
  "entry": "main.js",
  "type": "ankiplug"
}
```

Example entry file:

```js
var hooks = {
  onDeckOpen: function (payloadJson) {
    AnkiPlug.log("Reviewer opened: " + payloadJson);
  },
  onCardShown: function (payloadJson) {
    AnkiPlug.log("Card displayed: " + payloadJson);
  },
  onReview: function (payloadJson) {
    AnkiPlug.toast("Review saved: " + payloadJson);
  },
  onTest: function () {
    AnkiPlug.log("Plugin is ready");
  }
};
```

Hooks: `onDeckOpen`, `onCardShown`, `onReview`, and `onTest`. The payload is a JSON string; review events include the card ID and selected rating. Plugins can use `AnkiPlug.log(message)`, `AnkiPlug.toast(message)`, and a small on-device key/value store through `getData`, `setData`, and `removeData`. Storage is namespaced per plugin, limited to 32 KB and 100 keys, and cleared on uninstall. The plugin manager renders optional `summary` and `progress` (a number from 0 to 1) values as a status line and progress bar. Rhino keeps Java class access restricted and enforces per-hook instruction and stack limits. Plugins are executable code: install only packages you trust and leave the global switch off when you do not need them.

## Included plugin: Study Trail

The first companion plugin takes the broad review-progress idea from Anki Quest and pares it back to a calmer mobile fit: equal XP for every rating, a clear daily target, and a rolling seven-day activity count instead of a fragile streak. It has no speed scoring, penalties, random drops, network calls, or AI features. The plugin is independently implemented and includes no Anki Quest code or assets.

The `Study-Trail-1.0.0.zip` package is attached to the [AnkiPlug 2.25.4 release](https://github.com/Arvex-GH/AnkiPlug/releases/tag/v2.25.4). It requires AnkiPlug 2.25.4 or newer for namespaced plugin storage. Source lives in `plugins/study-trail/`.

## Build

Use the Gradle wrapper with JDK 21 (JetBrains Runtime, matching the upstream Gradle daemon configuration) and Android SDK platform 36:

```bash
./gradlew :AnkiDroid:testFullDebugUnitTest --tests 'com.ichi2.anki.plugins.PluginManagerTest'
node plugins/study-trail/test.js
./gradlew :AnkiDroid:assembleFullRelease -Duniversal-apk=true
python3 tools/package_study_trail.py /tmp/Study-Trail-1.0.0.zip
```

The APKs are produced under `AnkiDroid/build/outputs/apk/full/release/`. GitHub Actions builds the full release variant, packages Study Trail as a standalone AnkiPlug ZIP, and publishes both as workflow artifacts. A `v*` tag also attaches the APKs and plugin ZIP to a GitHub release.

The app uses application ID `com.arvex.ankiplug`, so it can sit alongside the official AnkiDroid app. It is a personal fork and is not an official AnkiDroid release.

## Upstream and licensing

This repository incorporates AnkiDroid v2.25.3 from [ankidroid/Anki-Android](https://github.com/ankidroid/Anki-Android), commit `d9bf072f814a0c37d30a694192593b31ff2df875`, under the GNU GPL-3.0-or-later. Upstream copyright notices, `COPYING`, and the `LICENSES/` directory are retained. AnkiDroid also incorporates components with their own licenses; see the upstream notices and per-file SPDX headers.
