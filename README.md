# Tern Code

A native Android client for [T3 Code](https://github.com/pingdotgg/t3code), in Kotlin and Jetpack Compose.

**Unofficial client for T3 Code. Not affiliated with, endorsed by, or maintained by T3 Tools, Inc.**

![The list of threads, a chat, and formatted text with code](docs/screens.png)

It shows the threads of all your machines in one list and lets you do in them what T3 Code does: start and steer agents, answer
their questions and approvals, read changes and review pull requests, browse files, use the terminal, dictate.

It is young: expect rough edges.

## Install

1. Download `tern-code-….apk` from the [latest release](https://github.com/IfkumRfnl/tern/releases/latest) on your phone and
   open it. Android 10 or newer; Android asks once whether your browser may install apps.
2. In T3 Code on your computer, open its connections and make a pairing link. Paste it into Tern Code.

**It updates itself.** Tern Code looks for new releases here, gets them on Wi-Fi and installs them with one tap, or by itself
while you are away. **Settings → About → Update by itself** turns that off.

## Build

You need JDK 21 and the Android SDK (platform 37).

```
./gradlew :app:assembleRelease
```

The APK is in `app/build/outputs/apk/release`, signed with your own debug key. Android does not install it over a released
one, which has another key: remove that first.

The **debug** build is for development: it speaks only to a test server on `127.0.0.1:4783`, never to a real machine.
[docs/guides/demo-scenes.md](docs/guides/demo-scenes.md) says how to start one with made-up threads.

## Tests

```
./gradlew test
```

## Where things are

| Folder | What |
|---|---|
| `app` | the app itself: start, navigation, connections |
| `core` | plain Kotlin: protocol, sync, outbox, Markdown, diffs |
| `data` | network, storage, keys, sign-in |
| `design-system` | colours, type, icons, base components |
| `feature` | one module per screen or area |
| `tools`, `fixtures` | the test server, and recordings from it (synthetic data only) |

This repository is a copy, kept up to date automatically, of the one the work happens in. Comments that name `PLAN.md`, a `T-0000`
number, a decision or an `evidence` folder point to working notes that are not published.

## Licence

MIT, see [LICENSE](LICENSE). Parts are ported from T3 Code and other projects; [NOTICE](NOTICE) names them and their licences.
