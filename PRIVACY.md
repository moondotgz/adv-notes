# Privacy policy

Adv Notes is an open-source note-taking app. This page describes what data the app handles. The developer runs no servers for the app and receives none of your data.

_Last updated: 2026-12-08_

## Your notes

Notebooks, pages, handwriting, imported PDFs, images and audio recordings are stored on your device, in the app's private storage. Nothing leaves your device unless you turn on one of the features below.

Recording a class uses the microphone only while you record (it carries on with the screen off or another app open, with a notification showing); the audio is written to your device's private storage and is never sent anywhere by the app itself.

## Google Drive sync (optional)

If you connect Google Drive, the app asks for the `https://www.googleapis.com/auth/drive.file` scope. This lets the app see and change **only the files it created itself**, in an "Adv Notes" folder in your Drive. It cannot read your other Drive files.

- Your notebooks, their imported PDFs, images and audio recordings are uploaded to, and downloaded from, that folder.
- The access token and your Google account email are kept on your device. The email is shown in settings so you can see which account is connected.
- Data goes directly between your device and Google. It does not pass through any server run by the developer.
- You can disconnect at any time in the app's settings, which revokes the app's access. You can also remove access at https://myaccount.google.com/permissions and delete the folder from Drive.

The app's use of information received from Google APIs adheres to the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), including the Limited Use requirements.

## AI features (optional)

When you use the solver, handwriting-to-text with an AI engine, or the AI chat tool, the content you select (an image of your selection or page, and any text you type) is sent to the AI provider **you choose and configure**: OpenAI, Anthropic, OpenRouter, a ChatGPT sign-in, a Claude Code sign-in, a custom endpoint you enter, or an on-device model that sends nothing anywhere. Your API keys and sign-in tokens are stored on your device in encrypted storage. Each provider's own privacy policy applies to what they receive. Nothing is sent to an AI provider unless you start a request.

## AI tools: Python and MCP servers (optional)

- **Python on this device:** when the AI (or you, in the developer console) runs Python, the code runs on your device in a sandboxed WebView. The Python runtime (Pyodide) and libraries such as numpy are downloaded once from the jsDelivr CDN (`cdn.jsdelivr.net`) and kept on the device. Packages you or the AI install with `install_python_package` come from PyPI. Your notes and code are not sent anywhere by this.
- **MCP servers:** if you add a remote MCP server, the AI may call its tools while answering; the arguments it chooses (for example a search query) are sent to that server, and the server's own privacy policy applies. Tokens you enter for servers are stored in encrypted storage on your device. The list of suggested servers is downloaded from the same public GitHub repository as the tools.

## Study features (optional)

- **Search handwriting** (off by default): when on, images of your pages are sent to your chosen AI provider so it can transcribe them for the search; the transcriptions are stored only on your device.
- **Check math as I write** (off by default): when on, an image of the lines you just wrote is sent to your AI provider after you pause.
- **Practice tests, Add to timetable and Make a graph** send images of the pages or the selection you chose to your AI provider when you use them.
- **Timetable reminders and widget** work entirely on the device, from the data you enter in the Timetable tool.

## Other network use

- **Tool marketplace:** the app downloads the list of available tools and their files from a public GitHub repository. No personal data is sent beyond what any web request includes (such as your IP address).
- **Update check (can be turned off in settings):** when the library opens, the app asks GitHub for the latest release of this project and, if you tap Update, downloads the APK from it. No personal data is sent beyond what any web request includes.
- **On-device model downloads:** model files are downloaded from Hugging Face when you ask for them.
- **Web tool:** pages you open in the built-in browser tool are loaded from the sites you visit.

## What the app does not do

No analytics, no advertising, no tracking, and no sale or sharing of your data. The developer does not collect crash reports or usage data.

## Deleting your data

Uninstalling the app removes everything stored on the device. Data synced to Google Drive stays in your Drive until you delete the "Adv Notes" folder.

## Contact

Questions: open an issue at https://github.com/moondotgz/adv-notes/issues
