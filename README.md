# LocalMind

A small Android chat app that runs LLMs on your phone, with an optional web-search switch.

## Build
**Android Studio** (current stable, JDK 17): open this folder, let Gradle sync, press Run.
**GitHub**: push this folder to a repo; the *Build APK* workflow produces `LocalMind-debug-apk`.

## Models (import with the Import model button)
| File | Engine | Where to get it |
|---|---|---|
| `.gguf` | llama.cpp (built from source, tag in `gradle.properties`) | Hugging Face, e.g. Qwen2.5 0.5B/1.5B Instruct Q4_K_M, SmolLM2, Gemma, Llama 3.2 |
| `.litertlm` | LiteRT-LM | `litert-community` on Hugging Face (pick the files ending in `.litertlm`) |

Several models can be imported. Use **Manage models** on the home screen to switch or delete.
Chat templates are picked from the file name (Gemma, Qwen/SmolLM, Llama 3, Phi-3); other GGUF models use a plain prompt, which works best with instruct models.

## Settings menu (⋮)
Web access, Think and Project folder live in the ⋮ menu (top right of the home and chat screens).

## Web access
The **Web access** switch controls all network use.
- **Off**: the app makes no network requests.
- **On**: each message first runs a keyless web search (Google News for news questions, otherwise DuckDuckGo, with Bing and Wikipedia as fallbacks). The current date and time are also added to the prompt. The top results are added to the prompt and the sources are shown under the answer.

Small models cannot call tools reliably, so the app searches for them rather than letting the model decide.

## Notes
- Your chat is saved on the device and restored when you reopen the app.
- The model stays loaded for 10 minutes after you leave the app, then unloads to free RAM and reloads when you return to the chat.
- CPU only, arm64 phones.
- Each engine's native library loads only when you use a model of that type.
- Older MediaPipe `.task` files are not supported; download the `.litertlm` version.

## Layout
- `core/AIEngine.kt`: engine interface and file-type routing
- `core/LiteRtLmEngine.kt`, `NativeLlamaEngine.kt` + `NativeLlama.kt` + `app/src/main/cpp/`: the two backends (GGUF runs on llama.cpp, downloaded and compiled at build time)
- `core/WebSearch.kt`: search and prompt building
- `core/PromptBuilder.kt`, `core/ModelStore.kt`, `core/ToolCalls.kt` + `core/FolderTools.kt` (project folder tools)
- `MainViewModel.kt`, `MainActivity.kt`, `ui/`

## Big models on a small phone
- Weights are memory-mapped: Android keeps the hot parts in RAM and reads the rest from storage, so a model larger than RAM can load.
- This only stays usable for mixture-of-experts models (e.g. Qwen3.6-35B-A3B: 35B total, about 3B active per token). A dense 35B model would need to read the whole file for every token.
- Keep 12+ GB of free storage. Expect roughly 1-3 tokens/second at best, with Think off.
- If a newer model architecture fails to load, raise `llamaTag` in `gradle.properties` to a newer llama.cpp release.

## Thinking
The **Think** switch (chat screen) turns on reasoning for Qwen3-family models. The reasoning appears in a collapsible "Thought process" block, separate from the answer. Off by default because it is much slower.

## Project folder (AI file access)
Menu → **Project folder…** and pick a folder. With a GGUF model loaded, the AI can list, read, search, create, edit and delete files in that folder (and only that folder) by calling tools. Each step shows as a 🛠 line in the chat; press ■ to stop.
- Deleted or overwritten files are first copied into `.localmind_trash` inside the folder.
- Best with Qwen-family instruct models (Qwen2.5/3/3.5). Small models make mistakes: use git in the folder and review changes.
- LiteRT-LM models cannot use the folder tools.

## Working in the background, notes and resume
- While the AI is working, a notification ("LocalMind is working") keeps the task alive with the screen off or the app closed. Stop it with the ■ button or the notification's Stop button.
- In project-folder mode the AI keeps short notes (`save_notes`) of its goal and progress. Notes and the chat are saved on the device.
- If the model is unloaded or the app is restarted mid-task, the app reloads the model and continues from where it left off. It gives up on auto-resume after two unexpected stops in a row.
- The task never stops by itself, except when the AI repeats the exact same step 12 times in a row.
- For long runs allow notifications and set battery use for LocalMind to "Unrestricted".

## Pictures
In project-folder mode the AI can draw PNG images and animated GIFs from simple shape/text commands (`draw_image`). This is programmatic art (logos, charts, sprites, simple animations), not photo-realistic AI images or video.

## Very large models
Model files are memory-mapped and, when the file is bigger than half of RAM, read from storage only as parts are needed (no whole-file prefetch). This works for mixture-of-experts models; a dense model larger than RAM is extremely slow.

## Apps and programs (APK, EXE, ...)
The phone cannot compile them. The AI writes the full source project plus a GitHub Actions workflow; push the folder to GitHub to get the built file.

## If it crashes or Android closes it
- On the next start the app tells you why it stopped (low memory, native crash, app error) and resumes the interrupted task automatically, with lower memory settings after each unexpected stop.
- Errors during a task are retried automatically (up to 8 times in a row) instead of stopping the task.
- For models bigger than half of your RAM the engine skips weight repacking (which would copy the whole model into RAM) and drops mapped model pages again when memory gets tight. Expect it to be slow; for long jobs a smaller model is far more reliable.
