# Hex Melior

A keyboard with dictation for Android, built from Hex by Anomaly.

**Unofficial. Hex Melior is an independent fork of Hex by Anomaly. It is not affiliated with, endorsed by or supported by Anomaly. Please report problems with this app here, not to them.**

<table>
  <tr>
    <td align="center"><img src="screenshots/keyboard.png" width="153" height="340" alt="Practice field with “What if I built Hex?” above the English keyboard"><br>English keyboard</td>
    <td align="center"><img src="screenshots/recording.png" width="153" height="340" alt="Listening panel with cancel and finish controls"><br>On-device dictation</td>
    <td align="center"><img src="screenshots/emoji.png" width="153" height="340" alt="Emoji picker in the practice field"><br>Emoji keyboard</td>
    <td align="center"><img src="screenshots/font-size.png" width="153" height="340" alt="English keyboard with the font size set to 130%"><br>Larger letters</td>
    <td align="center"><img src="screenshots/settings.png" width="153" height="340" alt="Settings with English selected and both sliders at 100%"><br>Keyboard settings</td>
  </tr>
  <tr>
    <td align="center"><img src="screenshots/speech-models.png" width="153" height="340" alt="Available on-device speech models"><br>Speech models</td>
    <td align="center"><img src="screenshots/add-language.png" width="153" height="340" alt="Add a language with the Polish typing pack"><br>Polish typing</td>
    <td align="center"><img src="screenshots/provider.png" width="153" height="340" alt="Empty Server URL, Model and API key fields"><br>Online provider</td>
    <td align="center"><img src="screenshots/keyboard-dark.png" width="153" height="340" alt="English practice keyboard in dark mode"><br>Dark keyboard</td>
    <td align="center"><img src="screenshots/recording-dark.png" width="153" height="340" alt="Listening panel in dark mode"><br>Dark dictation</td>
  </tr>
</table>

## Why I made this

I liked Hex and wanted a keyboard like it on my own Android phone. I wanted to type in my own languages, change the speech model, and choose my own AI provider. It began as the question "What if I built Hex?"

## What it does

- Hold the Hex key and speak; let go, and the text appears where you are writing. Tap the key instead for hands-free dictation, then finish or cancel.
- Choose your speech model. Whisper Tiny is built in and works offline; Whisper Small, Parakeet (English) and Cohere Transcribe 2 Nano can be downloaded.
- Pick up to three dictation languages in Settings and hold the space bar to switch between them. Automatic can also listen for the language you speak.
- Suggestions, next words, autocorrection and swipe typing help with typing, and emoji has search and favourites.
- Extra languages can be added as downloads. Polish typing is the first, a 3 MB pack.
- In Settings you can set the keyboard height and the size of the lettering on the keys, and choose light or dark, or follow your phone.
- You can add your own provider for online dictation, or for Instructions, which cleans up what you dictated. Both are off until you turn them on.

## Privacy

Typing and on-device dictation stay on the phone. Hex keeps no recording or transcript history, and dictation works offline by default.

If you turn on a provider, your recordings go to that provider for online dictation, and your dictated text goes to it for Instructions. That provider's own rules apply, and Hex cannot control what it keeps.

Hex skips online services in password and other private fields, and blocks dictation in recognised password fields.

## Install

Download the APK from the Releases page and install it. This is a test build, for Android 12 or later on 64-bit ARM. It was tested on an emulator and has been used on a Pixel 7. Afterwards, choose Hex as your keyboard in Android Settings and allow the microphone.

## Known limits

- The screen reader does not speak the "Hold Hex to talk" hint while the Hex key is held.
- Polish is the only language you can download so far.
- This is a test build with test-build signing, not a store release.

## Credits and licence

Hex Melior is a fork of Hex by Anomaly (github.com/anomalyco/hex), used under the MIT licence. Thank you to Anomaly and to everyone who contributed to Hex. Third-party components and their licences are listed in THIRD_PARTY_NOTICES.md, which ships with the app.
