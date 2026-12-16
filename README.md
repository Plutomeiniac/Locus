# Locus

A fully local personal AI agent for Android. Locus runs GGUF models with llama.cpp on the
device, and works on folders you authorize through the Storage Access Framework (SAF).
After a model is downloaded, it needs no network.

- Native Kotlin + Jetpack Compose. No web view, no root.
- Default model: Qwen3 4B Instruct 2507 (Q4_K_M, 2.5 GB).
- Agent loop: plan, call tools, inspect results, recover from failures.
- 18 tools: list, search, read (text/PDF/DOCX/ODT), find duplicates, organize, copy, move,
  rename, delete (to trash), write, reports, summaries, persistent memory.
- Reads run automatically. Delete, move and overwrite always ask first. Creating files asks
  first after the agent has read untrusted content. Every change is logged and can be undone.

See `docs/RESEARCH.md` for design decisions, reused components and the safety model.

## Install the APK

1. Copy `Locus-0.1.0-arm64.apk` to the phone.
2. Open it in the Files app. Allow "Install unknown apps" for that app when asked.
3. On Xiaomi/HyperOS: if the installer blocks it, turn off "Security scan" for that one install.

Requirements: Android 10 (API 29) or later, arm64 phone. 8 GB RAM or more for the 4B model.

Updates: install a newer APK over the old one. It must be signed with the same key
(`D:\android-dev\keys\locus-release.jks`). Data and models are kept. Do not uninstall first:
uninstalling deletes the downloaded models and the chat history.

## Download a model

Open **Models**. The app reads your RAM and marks one model "Recommended".

- Tap **Download** on a catalog model. The download runs in the background, resumes after a
  network drop, and is checked against the SHA-256 published by Hugging Face.
- Or search Hugging Face from the same screen and pick any `.gguf` file.
- Or tap **Import .gguf from storage** to copy a `.gguf` file you already have.

Models live in `Android/data/app.locus/files/models/`, outside the APK.

To copy a model from a PC instead:

```sh
adb push Qwen3-4B-Instruct-2507-Q4_K_M.gguf /sdcard/Android/data/app.locus/files/models/
```

Then open Models; it rescans the folder each time the screen opens.

## LoRA adapters

A LoRA adapter fine-tunes the loaded model for a style or task without replacing it. Locus can
only *use* adapters; it cannot train them. On-device training is not supported.

1. Train on a PC, for example with Unsloth or Hugging Face PEFT, on the same base model you run
   on the phone (`Qwen/Qwen3-4B-Instruct-2507` for the default model).
2. Convert the adapter to GGUF with llama.cpp, against that same base model:

   ```sh
   python convert_lora_to_gguf.py path/to/lora-output --base-model-id Qwen/Qwen3-4B-Instruct-2507 --outtype f16
   ```

3. Copy the `.gguf` to the phone, load the base model, then **Models > Adapters > Import LoRA
   adapter**. Locus refuses files that are not adapters or do not match the loaded model.
4. Turn the adapter on and set its scale (0 to 2, default 1). Enabled adapters are re-applied
   after every model load. Changing them makes the next message re-read the system prompt once.

Adapters live in `Android/data/app.locus/files/adapters/`.

## Skills

A skill is a Markdown file the assistant reads when a request matches it:

```md
# Weekly file report
description: Write a Markdown report of what changed in a folder this week
1. Call search_files with modified_after set to 7 days ago.
2. ...
```

Add one in **Skills**: write it, import a `.md` file, or **Install from link** (max 16 KB per
skill). The common `SKILL.md` format with YAML front matter (`name:`, `description:`) is also
accepted. Only enabled skills are listed to the model. Skills are plain instructions: every action
they lead to still needs the usual approval.

**Install from link** takes a GitHub repository or folder link (its `SKILL.md` files are listed,
up to 10, via `api.github.com` and `raw.githubusercontent.com`) or any https link to a skill `.md`
file. With Internet tools on, you can also paste a link in chat ("install the skills from
https://github.com/…"); the agent's `install_skill` tool only fetches. Each skill is shown in full
with its source and is installed only when you tap **Install**. Scripts and other files in a
repository are never downloaded or run.

## Phone control

Settings > Agent & safety > **Phone control** lets the agent operate other apps: open an app,
read the screen, tap, type, scroll, press Back or Home. Turn on **Locus phone control** in
Android Settings > Accessibility as well. On Android 13+ a sideloaded app's accessibility switch
is greyed out at first: open App info for Locus, tap the ⋮ menu, choose **Allow restricted
settings**, then turn it on.

Taps and typing ask first. When Locus is in the background the request arrives as a
notification with **Allow** and **Deny**. **Auto-approve phone actions** skips that; on-screen
text can steer the agent, so only turn it on if you accept that risk. Screen content counts as
local data: after reading the screen, web requests need approval. Locus never types passwords.

## All files access

The Android folder picker is limited on some phones (HyperOS shows "Can't use this folder").
**Permissions > All files access** opens the system setting; once granted, **Add folder** uses an
in-app folder browser. The agent still only sees folders you add, and the same approvals apply.

## First run

1. Onboarding asks for notification permission, used only for the "agent running" and
   download notifications.
2. **Permissions**: add one or more folders. Start with a test folder, not your whole storage.
3. **Models**: load a model.
4. **Chat**: ask, for example, "find duplicate files in Downloads and show me what you would
   delete". Approve or reject each change in the approval sheet.

Undo any change from **History**. Deleted items go to `.locus-trash` inside the same folder.

## Device testing checklist (Xiaomi 17 Pro Max)

These cannot be checked on an emulator. Each needs the real phone.

| Check | How | Expect |
|-------|-----|--------|
| Model load (CPU) | Models, load 4B Q4_K_M | Loads in under ~15 s |
| CPU variant | Performance, system info | Shows an armv9.x variant (SME on 8 Elite Gen 5) |
| CPU speed | Performance, Benchmark CPU | Prompt and generation tokens/s recorded |
| GPU (OpenCL) | Performance, "Benchmark GPU vs CPU" | Probe passes; or falls back to CPU with a message. Never crashes the main app |
| Thermal | 10-minute agent task | Status shown; pauses at "severe", stops at "critical" |
| Background run | Start a task, lock the screen | Task continues (notification visible) |
| Battery limits | Permissions, "Open battery settings" | Opens HyperOS autostart / no-restrictions screens |
| Share menu | Share a PDF from Files to Locus | Appears as attachment in Chat |
| SAF grant survives restart | Reboot phone | Folders still listed in Permissions |

NPU: not used. The llama.cpp Hexagon backend needs Qualcomm's proprietary SDK, so it is not
built. GPU speed is not claimed until the checklist above is run on the phone.

## Build from source

Toolchain (installed on `D:`): JDK 21, Android SDK 35, NDK 29.0.14206865, CMake 3.31.6.

```sh
source /d/android-dev/env.sh
scripts/fetch-llama.sh            # vendors llama.cpp at the pinned commit
scripts/build-opencl-sdk.sh       # optional: OpenCL headers + loader stub for the GPU backend
./gradlew testDebugUnitTest lintDebug
./gradlew assembleRelease         # needs keystore.properties
```

`local.properties`:

```
sdk.dir=D\:\\android-dev\\sdk
locus.openclSdk=D\:/android-dev/opencl/sdk
```

`keystore.properties` (never commit it):

```
storeFile=D:/android-dev/keys/locus-release.jks
storePassword=...
keyAlias=locus
keyPassword=...
```

Back up the keystore. Without it you cannot ship an update that keeps user data.

## Privacy

By default the only network traffic is to `huggingface.co` and its download CDN, for model
search and model downloads. Conversations, files and memories never leave the phone. Android
backup is disabled, so app data is not copied to cloud backups.

**Internet tools (optional, off by default).** Settings → Agent & safety → Internet tools lets
the agent search the web (DuckDuckGo's HTML endpoint) and drive an in-app browser. When it is on:

- Search queries go to `html.duckduckgo.com`, and pages the agent opens are loaded from those
  websites, like in any browser. Web content is treated as untrusted data.
- Once a task has read your files, an attachment or saved notes, every web request needs your
  approval, and the approval shows the exact URL or query. Typing into a page and pressing any
  button always needs approval, showing the text, the element and the site. Locus never types
  passwords.
- **Auto-approve web actions** (off by default, under Internet tools) lets clicks and typing run
  without asking. It still asks once a task has read your files, an attachment or saved notes.
- The Browser screen shows the same page the agent uses. You can log in to sites there yourself;
  cookies are kept on the phone. The browser only loads http(s) pages (cleartext http is blocked
  by the app's network policy), with no file access, downloads, location, camera or microphone.

- `install_skill` fetches skill files from a link you give (see Skills). It never installs them.

When the setting is off, the web tools are not offered to the model at all.
