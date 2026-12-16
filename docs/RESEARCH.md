# Research and architecture decisions

Date of research: 2026-12-16. Facts are dated; versions move quickly.

## What was reused

| Need | Component reused | License | Why |
|---|---|---|---|
| GGUF inference | **llama.cpp / ggml** (`ggml-org/llama.cpp`, pinned in `third_party/llama.cpp.COMMIT`) | MIT | Mature, fastest portable CPU inference on ARM, supports Qwen3 / Qwen3.5, has an Adreno OpenCL backend. Not reinvented. |
| Portable CPU kernels | ggml `GGML_CPU_ALL_VARIANTS` + `GGML_BACKEND_DL` (same flags as upstream `examples/llama.android`) | MIT | One APK carries arm64 variants from ARMv8.0 up to ARMv9.2+SME; the best variant is picked at runtime by `ggml_backend_score`, so no illegal-instruction crashes on older phones. |
| ARM micro-kernels | KleidiAI (`GGML_CPU_KLEIDIAI=ON`, as upstream) | Apache-2.0 | Arm-optimized int8 matmul kernels. |
| PDF text | PdfBox-Android (`com.tom-roush:pdfbox-android`) | Apache-2.0 | Android's `PdfRenderer` renders bitmaps only, it cannot extract text. |
| Storage | Android Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`, `takePersistableUriPermission`, `DocumentsContract`) | platform | Official, no broad storage permission, user picks exact folders, grants persist across restarts/updates. |
| Persistence | Room, DataStore, WorkManager | Apache-2.0 | Standard Jetpack. |

### Studied but not embedded
- **PocketPal AI** (MIT, React Native + llama.rn). Lessons applied: curated model list with RAM-fit checks before download; show size before download; built-in benchmark; optional partial GPU offload. Not reused as code because it is React Native, and this app must be native Kotlin/Compose.
- **Google AI Edge Gallery** (Apache-2.0). Uses LiteRT/MediaPipe `.task`/`.litertlm` models, not GGUF. Lessons applied: allowlist of known-good models, benchmark screen, keep models outside the APK.
- **upstream `examples/llama.android`** (`com.arm.aichat`). Its CMake flags were adopted. Its JNI keeps global state for one model and uses `common` + Jinja templates. Locus writes its own small JNI bridge instead: a session handle, KV-prefix reuse across agent steps, abortable prefill, UTF-8-safe byte streaming, and no dependency on `common`.

## Model choice: Qwen3 4B
- Default: **Qwen3-4B-Instruct-2507 Q4_K_M** (`unsloth/Qwen3-4B-Instruct-2507-GGUF`, 2,497,281,120 bytes, verified against the HF API). It is a non-thinking model with reliable Hermes-style JSON tool calls.
- Alternatives in the catalog: Qwen3-4B (thinking, official `Qwen/Qwen3-4B-GGUF`), Qwen3-1.7B Q8_0 (low-RAM phones), Qwen3-8B Q4_K_M (12 GB+), Qwen3.5 4B / 0.8B (optional; hybrid DeltaNet architecture, XML tool calls).
- Tool-call formats handled by `ToolCallParser`: Hermes JSON (`<tool_call>{"name":…,"arguments":…}</tool_call>`, Qwen2.5/Qwen3) and XML functions (`<tool_call><function=…><parameter=…>`, Qwen3.5 / Qwen3-Coder). Format is chosen from the GGUF's embedded chat template.
- Known upstream issue (llama.cpp #20837): Qwen3.5 sometimes emits tool calls inside `<think>`; the parser recovers those. Tool turns run with thinking off by default.

## Local tool calling design
- llama.cpp's C API cannot run Jinja chat templates with tools, so `ChatFormat` renders the Qwen ChatML layout itself (matching the official templates; unit-tested).
- Model output is **only data**: parsed → validated against a typed schema (`ToolValidator`: required args, types, ranges, enums, unknown-arg rejection, control characters) → planned (`Tool.plan` computes the exact change list without side effects) → approval when required → executed. No model text is ever executed as a command.
- Grammar-constrained decoding (`llama_sampler_init_grammar_lazy_patterns`) was considered. Not used in v1: validation + error feedback was sufficient in tests, and grammars interact badly with thinking output.

## Hardware acceleration
- **CPU (all devices):** universal path. Threads default to performance cores only (`DeviceProfiler.recommendedThreads`), which is faster and cooler than using every core.
- **GPU — OpenCL on Adreno:** upstream-recommended path for Snapdragon (verified upstream on Adreno 750/830/840; accelerated quants include Q4_0, Q8_0, Q4_K, Q6_K). Built as a separate dynamic backend (`libggml-opencl.so`) linked against a Khronos ICD-loader stub that is *not* packaged; on the phone the vendor driver is loaded through `<uses-native-library android:name="libOpenCL.so" android:required="false"/>`.
  - Safety: the backend is never loaded at startup. `GpuProbe` first loads it in a disposable `:gpuprobe` process; if the vendor driver crashes, only that process dies, the result is cached per OS build, and the app stays on CPU. GPU is opt-in in Settings.
  - Qualcomm's prebuilt binary kernels (separate license, downloaded at build time) are disabled.
- **GPU — Vulkan:** not built. 2026 upstream reports show Vulkan slower than CPU or producing corrupted output on Adreno; Mali data is sparse.
- **NPU — Qualcomm Hexagon:** `GGML_HEXAGON` exists upstream (HTP v73–v81) but requires Qualcomm's proprietary Hexagon SDK and toolchain at build time; not included. **MediaTek NeuroPilot / Google Tensor TPU:** no ggml backend; would require vendor LiteRT delegates and non-GGUF models. The app states this honestly in the Performance screen instead of claiming NPU support.

## Android integration
- Share target (`ACTION_SEND`/`SEND_MULTIPLE`) for text, PDF, DOCX, ODT, JSON and images. Shared documents are read once with the temporary grant, marked untrusted, and attached to the message. Images are accepted, but the text models cannot see them.
- Foreground service only while a task runs (`specialUse`), plus WorkManager foreground downloads (`dataSync`).
- OEM battery restrictions: `OemGuide` gives manufacturer-specific steps (Xiaomi/HyperOS, Samsung, vivo, OPPO/realme/OnePlus, Huawei/Honor, Pixel) and opens the public settings screen. No hidden APIs.
- **Tasker:** investigated. Possible future integration via an exported, permission-protected `BroadcastReceiver` or a Tasker plugin (Locale API). Not shipped, because an exported entry point that can trigger file operations needs its own threat model.
- **Shizuku:** investigated. It would allow ADB-level operations, which this app does not need. Not shipped; the app never needs root, ADB or Shizuku.

## Safety model (summary)
- Scope: only user-picked SAF trees; agent paths are `/<root>/...`, parsed with traversal rejected, resolved by walking from the granted root.
- Approval: move, rename, overwrite, delete and organize **always** need approval, with a full change preview. After any document content has been read in a task, creating files also needs approval (prompt-injection defence).
- Recovery: deletes go to `/<root>/.locus-trash/`; overwrites keep a backup; every change is logged in Room with an inverse operation (undo per item or per task).
- Limits: max steps, max 4 calls per step, per-tool timeout, repeated-call detection, abort after 3 failing steps, cancellation reaches the native decode loop via `abort_callback`.
- Device protection: RAM-fit check before load (refuses models over ~65% of RAM), mmap (no mlock), thermal guard (waits at SEVERE, stops at CRITICAL), GPU probed out-of-process.
- Privacy: by default the network is used only for HTTPS GETs to an allowlist of Hugging Face hosts (checked on every redirect hop); cleartext disabled; backups and device transfer disabled for all app data.
- Internet tools (opt-in, off by default): `web_search` (DuckDuckGo HTML endpoint, HTTPS only, 15 s timeouts, 1 MB cap) and `browser_open/read/click/type/back/scroll` on one shared WebView (JavaScript and DOM storage on; file/content access, downloads, geolocation, camera and mic off; no `addJavascriptInterface`, only `evaluateJavascript`; Safe Browsing on; mixed content never; only http/https navigation). When off, the tools are not in the prompt and cannot be called.
- Exfiltration guard: a separate `localDataRead` flag is set when file tools, attachments or `recall` put local data in context (also carried over from earlier turns). After that every network call (search, open, link click) needs approval showing the exact URL or query. Typing into pages and pressing non-link elements always need approval showing the text, element label and host; the element is re-checked right before acting, and password fields are refused. Web content taints the task like documents do, and the system prompt forbids following page instructions or putting personal data into URLs, searches or forms.
