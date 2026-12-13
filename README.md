# AnkiPlug

AnkiPlug is an original Android flashcard app inspired by AnkiDroid, with an AnkiWeb add-on marketplace workflow. It is not a copy of AnkiDroid source code; AnkiDroid is GPL-licensed, so AnkiPlug implements an Anki-style experience from scratch under this repository's MIT license.

## Features

- Create decks and cards
- Study due cards with Again / Hard / Good / Easy grading
- Import `.apkg` decks into the local library (text fields only; media is not imported in v1)
- Browse and search AnkiWeb add-ons
- Install AnkiWeb packages or local `.zip` / `.ankiaddon` packages
- Enable, disable, test, and uninstall installed plugins
- Run AnkiPlug-native JavaScript hooks on Android

## Desktop add-on compatibility

Most AnkiWeb add-ons are Python programs for desktop Anki. They cannot run unmodified inside an Android app. AnkiPlug downloads and stores desktop add-on packages as `desktop` entries for reference, but never executes their Python code. Android execution is reserved for AnkiPlug JavaScript plugins. Marketplace availability and package formats are controlled by AnkiWeb and may change.

JavaScript hooks run in Rhino with Java package access restricted and a per-hook instruction limit. Plugins can use only the API listed below. Install JavaScript plugins only from sources you trust.

## AnkiPlug plugin package format

A JavaScript plugin is a zip containing `manifest.json` and its entry script (default `main.js`):

```json
{
  "id": "com.example.hello",
  "name": "Hello Plugin",
  "version": "1.0.0",
  "author": "Example",
  "description": "Logs study events.",
  "entry": "main.js",
  "permissions": []
}
```

Example `main.js`:

```js
var hooks = {
  onDeckOpen: function (payload) {
    AnkiPlug.log("Deck opened: " + payload);
  },
  onCardShown: function (payload) {
    AnkiPlug.log("Card shown: " + payload);
  },
  onReview: function (payload) {
    AnkiPlug.toast("Reviewed: " + payload);
  },
  onTest: function (payload) {
    AnkiPlug.log("Due cards: " + AnkiPlug.getDueCount());
  }
};
```

Available API:

- `AnkiPlug.log(message)`
- `AnkiPlug.toast(message)`
- `AnkiPlug.getDeckCount()`
- `AnkiPlug.getTotalCards()`
- `AnkiPlug.getDueCount()`

Available hooks: `onDeckOpen(payloadJson)`, `onCardShown(payloadJson)`, `onReview(payloadJson)`, and `onTest(payloadJson)`. The `permissions` field is informational in v1; plugins receive only the fixed API listed here.

## Build

With JDK 17 and Android SDK platform 34 installed:

```bash
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. GitHub Actions builds and uploads it as an artifact on branch pushes and pull requests.

The prototype release variant uses the machine's generated Android debug key so the APK can be sideloaded. That key is not suitable for Play Store publication or signing future production updates; configure a protected release key before production distribution.

## GitHub release

Push a tag such as `v1.0.0`; the Android CI workflow builds the APK and publishes it as a GitHub release asset.
