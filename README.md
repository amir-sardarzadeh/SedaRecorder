# Seda Recorder

A voice, screen and call recorder for Android 10 and newer, made for phones whose own recorder can't pause.
Everything stays on the phone. No ads, no account.

## Install

1. Download `SedaRecorder.apk` from the [latest release](https://github.com/amir-sardarzadeh/SedaRecorder/releases/latest) on the phone and open it.
2. Android asks once whether that app may install apps. Allow it. If Play Protect warns about an
   unknown developer, choose "More details" and then "Install anyway".
3. **On Xiaomi, Redmi and Poco phones:** open Settings in the app, then "Keep recordings running", and do
   the three steps there. Without them the phone may stop a long recording while the screen is off.

## What it does

**Recording**
- Pause and resume as often as you like, in one file and without clicks: in the app, the notification,
  the lock screen, the quick settings tile and the home screen widget.
- FLAC and WAV (lossless, up to 96 kHz and 24 or 32 bit), MP3, OGG (Opus) and M4A (AAC). Mono or stereo.
- Two boxes while recording: the waveform, and the frequencies (spectrum, over time, sung notes, or notes on two staves).
- Equalizer, flat until you change it: 31 bands, or a curve with points like in Adobe Audition, with the
  live sound behind it. Presets, and you can save your own.
- Silences the phone and rejects calls while recording, then puts everything back.
- Markers, automatic volume, overload protection, rumble filter, leaving out silence, stopping after a
  set time, headset microphones, listening while recording.
- If the phone runs empty or full, or the app is killed, the recording is saved the next time it opens.

**Screen recording**
- Start and stop from the app or from the panel you pull down, next to Wi-Fi and Bluetooth. The app adds
  the button there itself: Screen, then "Add to the pull-down panel".
- Sound of the phone, the microphone, both, or none. The microphone goes through the same equalizer.
- 480p, 720p or full size, 30 or 60 pictures per second, upright or sideways, the whole screen or one app.
- Floating buttons to pause, set a marker, draw on the screen and stop. Your face in a circle, if you like.
- Everything below works for videos too: speed, loop, cutting, waveform, notes, and speech to text,
  which is shown as subtitles.

**Calls**
- Records your side of phone, WhatsApp and Telegram calls, and the other side while the loudspeaker is on.
  With a button that appears during a call, or always.
- Has to be switched on once: Settings in the app, then "Record calls". See below.

**Listening**
- Speed 0.25× to 4× and pitch, independent of each other. A–B loop, skip silence, equalizer.
- Cut, join, convert, make louder. The original always stays.
- Sung notes as a list, or as a MIDI file.

**Sheet music**
- Writes the notes of a recording, or of any music you import with **+**, as real sheet music: right and left
  hand, a singer on a staff of their own, key, time signature, tempo, chord names, sections and dynamics.
- For classical, pop and Persian music. It finds the dastgāh, writes koron and sori into the key signature,
  and writes an āvāz without bars.
- Songs are taken apart first (voice, bass, drums, other instruments), so the voice gets its own line.
- Practise with notes that fall onto a keyboard, in a colour for each hand: slower, in another key, one hand
  only, with a click, and with a loop from bar to bar.
- Tap a note to correct it. Key, dastgāh, time signature, tempo and staves can be changed too.
- PDF, picture, MusicXML (MuseScore, Sibelius, Finale) and MIDI.
- All of it runs on the phone. The networks for it are inside the app, so nothing is downloaded.

**Speech to text**
- On the phone, without internet: Persian (99 MB download), or 1600 languages including Kurdish and
  Arabic (365 MB). Also live, while recording.
- Optional, with your own key: OpenAI or Google, and GPT to smooth the text out.
- Tap a line to hear it, correct it, share it as TXT or SRT.

**Tuner**
- Guitar, bass, ukulele, violin, viola, cello, setar, tar, kamancheh, oud, bağlama and santur, with
  reference notes, quarter tones (koron, sori) and an adjustable A4.
- Scroll the octave and note rows to play any chromatic reference. Choose Low pitch sensitivity
  in Settings → Notes and tuning for a steadier reading with vibrato.
- Select a Persian dastgāh to tune to its reference pitches and hear them as synthesized piano,
  ney, violin or tār. The presets use 50-cent korons and draw on the
  [Foundation for Iranian Studies' modal scales](https://fis-iran.org/ebook/persian-system-of-modes/).

**Look**
- Light and dark, following the phone. Also sideways, on tablets and with large text.
- The home screen widget and the floating buttons have the same look.

## What's new in 1.4

- Sheet music, with a tab of its own in the player and a fourth picture while recording. See above.
- Import has a **+** button in Recordings.
- The needle glides instead of jumping, loops end more exactly, and the tabs stay readable with large text.
- The player remembers its tab when you come back from another page.

## What's new in 1.3

- The tuner has separate octave and note scrollers for chromatic reference playback.
- Seven Persian dastgāhs have reference notes in synthesized piano, ney, violin and tār.
- Settings → Notes and tuning has three pitch sensitivity levels. Use Low for a steadier reading with vibrato.

## What's new in 1.2

- Every page, icon, the widget, the floating buttons and the app icon are redesigned. Nothing was removed.
- The list shows a small waveform or a picture for each recording, and groups them by day.
- After a recording, a card offers to listen, rename or share right away.
- The transcript follows along while the recording plays.
- The player starts with the frequencies over time, so the whole recording can be seen at once.
- Installing it over 1.1 keeps all recordings and settings.

## Good to know

- Calls in WhatsApp, Telegram and similar apps can be silenced but not rejected. Android doesn't allow it.
- **Recording calls** uses Android's accessibility switch, because Android silences every other app during
  a call. If the switch is greyed out, open the app's page in the phone's settings, tap the three dots and
  then "Allow restricted settings". The app reads nothing on the screen.
- Only the microphone can be heard in a call, so without the loudspeaker the other person is missing. If the
  phone's own dialer has a record button, that sounds better: share its file with this app for a transcript.
- In many countries you must tell the other person that you are recording.
- Google Play doesn't accept apps that record calls this way.
- Banking apps and streaming services stay black in screen recordings, and some apps don't let their sound
  be recorded. Android asks for permission before every screen recording, and newer versions stop it when
  the phone is locked.
- **Sheet music is a draft, not a printed edition.** A piano on its own comes out best, then single melodies.
  Several instruments at once are written as one, and a loud band gets simplified. Persian instruments that
  play together can't be told apart. Choosing what is playing before the app listens helps, and so does
  setting the time signature or the dastgāh afterwards.
- The app writes down at most 15 minutes at a time. For another part, set a loop around it first.
- Real stereo needs a phone that offers both its microphones. The app says so if both sides are the same.
- If the phone dies, up to the last 5 seconds can be missing.
- **The Persian speech model may not be used commercially** according to the package it comes in
  (CC BY-NC 4.0). Its original page says Apache 2.0. Ask its makers before selling the app.

## Building it

Needs JDK 21 and the Android SDK (platform 37, NDK 30, CMake 3.31.6).

    ./gradlew assembleRelease

- `tools/make-icons.py` (Python) draws all icons. Change them there, not in `res/drawable`.
- Colours, corners and letters are set in `ui/Theme.kt`, cards and buttons in `ui/Parts.kt`.
- `./gradlew test` runs the unit tests. `tools/check-samples.sh` compares the files they write with ffmpeg.
- `-Pemulator` adds the processor type of the Android emulator.
- `-PmockServer=http://10.0.2.2:8765` makes a separate test app that uses `tools/mock-server.mjs` instead
  of the real microphone, speech services and downloads.
- The app is signed with this computer's debug key (`~/.android/debug.keystore`). Keep that file: updates
  only install over an app signed with the same key. Google Play needs a key of your own.

Where things are, in `app/src/main/java/com/seda/recorder`:

| Folder    | What it does                                                   |
|-----------|----------------------------------------------------------------|
| `sound`   | Equalizer, filters, frequency analysis, note recognition       |
| `files`   | Writing and reading FLAC, WAV, MP3, OGG, M4A and MP4            |
| `record`  | Microphone, recording, calls, notification, silent mode, widget, tiles |
| `screen`  | Screen recording, the phone's sound, floating buttons, camera  |
| `library` | List of recordings, editing, saved waveforms                   |
| `play`    | Player                                                         |
| `score`   | Hearing notes and beats, rhythm, keys and dastgāhs, engraving, MusicXML and MIDI |
| `speech`  | Speech models, transcripts, online services                    |
| `tuner`   | Instruments and reference notes                                |
| `ui`      | Screens                                                        |

## Made with

- [LAME](https://lame.sourceforge.io) 3.100, MP3 encoder (LGPL, see `app/src/main/cpp/lame/COPYING`)
- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 2.0.4, speech recognition (Apache 2.0), in `app/libs`
- [ONNX Runtime](https://github.com/microsoft/onnxruntime) 1.32.0 (MIT), also inside sherpa-onnx
- [Piano transcription](https://github.com/bytedance/piano_transcription) by Qiuqiang Kong and others
  ([weights](https://zenodo.org/records/4034264) CC BY 4.0), made smaller: `piano.onnx`
- [Basic Pitch](https://github.com/spotify/basic-pitch) by Spotify (Apache 2.0): `notes.onnx`
- [Beat This!](https://github.com/CPJKU/beat_this) by Johannes Kepler University Linz (MIT), the small model, made smaller: `beats.onnx`
- [SCNet](https://github.com/starrytong/SCNet) (MIT), separates voice and instruments: `separate.onnx`
- [Bravura](https://github.com/steinbergmedia/bravura) by Steinberg (SIL Open Font License 1.1), a selection of its signs under the name Seda Music: `res/font/score.otf`
- [Silero VAD](https://github.com/snakers4/silero-vad), speech detection (MIT), in `app/src/main/assets`

The speech models are downloaded by the app and are not part of this repository.
