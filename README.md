# Music Processor

A command-line tool that automatically **renames**, **tags**, and **embeds album art** into your offline music library — built for music downloaded via SpotiMate, SpotiDown, or YouTube.

---

## What It Does

For every audio file in a given folder that starts with a known downloader prefix (e.g. `SpotiMate.io - Artist - Title.mp3`), the tool will:

1. **Strip the prefix** and rename the file cleanly (`Artist - Title.mp3`)
2. **Look up the track** on the iTunes Search API (no account or API key needed)
3. **Embed ID3 metadata** — title, artist, album, genre, year, track number, disc number
4. **Download and embed album art** at 600×600 resolution directly into the file

Supports `.mp3`, `.m4a`, and `.flac` files.

---

## Prerequisites

| Requirement  | Version      | Install                              |
| ------------ | ------------ | ------------------------------------ |
| Java (JDK)   | 11 or higher | [adoptium.net](https://adoptium.net) |
| Apache Maven | Any recent   | See below                            |

### Installing Maven

**Arch / CachyOS / Manjaro:**

```bash
sudo pacman -S maven
```

**Ubuntu / Debian:**

```bash
sudo apt install maven
```

**macOS (Homebrew):**

```bash
brew install maven
```

**Windows:**
Download from [maven.apache.org](https://maven.apache.org/download.cgi) and add to PATH.

---

## Project Structure

After downloading, your folder should look like this:

```
music-processor/
├── pom.xml
└── src/
    └── main/
        └── java/
            └── com/
                └── musicprocessor/
                    └── MusicProcessor.java
```

> ⚠️ `pom.xml` **must** be at the project root (same level as `src/`), not inside `src/`.

---

## Setup & Build

```bash
# 1. Navigate to the project root (where pom.xml lives)
cd ~/music-processor

# 2. Build the fat JAR (downloads dependencies automatically — needs internet)
mvn package
```

This creates `target/music-processor-1.0.jar` with all dependencies bundled in.

---

## Running

```bash
java -jar ~/music-processor/target/music-processor-1.0.jar
```

You will be prompted to enter a directory path:

```
  ♪ Music Processor — Rename + Tag + Art

  Enter directory path: /home/yourname/Music/Downloads
```

Paste the path to the folder containing your downloaded music files and hit Enter. The tool processes every matching file and prints a live log of what it renamed and tagged.

> **Tip:** You can use `~` in the path — it gets expanded automatically.

---

## Example Output

```
  ♪ Music Processor — Rename + Tag + Art

  Scanning: /home/bent/Music/Downloads

  [→] SpotiMate.io - Daft Punk - Get Lucky.mp3
      Renamed to: Daft Punk - Get Lucky.mp3
      Searching:  Daft Punk – Get Lucky
      ✓ Album art embedded
      ✓ Tags written: Daft Punk – Get Lucky [Random Access Memories, 2013]

  [→] SpotiDown.App - Kendrick Lamar - HUMBLE..mp3
      Renamed to: Kendrick Lamar - HUMBLE..mp3
      Searching:  Kendrick Lamar – HUMBLE.
      ✓ Album art embedded
      ✓ Tags written: Kendrick Lamar – HUMBLE. [DAMN., 2017]

  ✓ Done! 2 file(s) processed.
```

---

## Customising the Java File

All user-facing customisation is in `MusicProcessor.java`. You do not need to touch `pom.xml`.

### 1. Add or change downloader prefixes

Find this block near the top of the file:

```java
private static final String[] PREFIXES = {
    "SpotiDown.App -",
    "SpotiDown -",
    "SpotiMate.io -",
    "SpotiMate -",
    "Spotify -"
};
```

Add any prefix string you see on your downloaded files. The tool strips whichever one matches first. Example:

```java
"YT-DLP -",
"SoundCloud - ",
"My Custom Prefix -"
```

> Make sure to include the trailing space and dash exactly as it appears in your filenames.

---

### 2. Change the filename parsing pattern

By default, the tool expects filenames in the format `Artist - Title.mp3` after the prefix is removed. This logic is here:

```java
if (nameNoExt.contains(" - ")) {
    int sep = nameNoExt.indexOf(" - ");
    artist  = nameNoExt.substring(0, sep).trim();
    title   = nameNoExt.substring(sep + 3).trim();
}
```

If your files use a different separator (e.g. `_` or `–`), change `" - "` to match your format. If there is no separator at all and the whole filename is just the title, the fallback already handles that automatically.

---

### 3. Change album art resolution

iTunes serves art at multiple resolutions via URL. The tool currently fetches 600×600:

```java
artUrl = artUrl.replaceAll("\\d+x\\d+bb", "600x600bb");
```

You can change `600x600bb` to:

- `1200x1200bb` — highest quality (larger file size)
- `300x300bb` — smaller, faster
- `100x100bb` — thumbnail only (not recommended)

---

### 4. Add support for more file formats

The tool currently processes `.mp3`, `.m4a`, and `.flac`. To add more formats supported by JAudioTagger (e.g. `.ogg`, `.wav`):

```java
private static boolean isSupportedAudio(String name) {
    String lower = name.toLowerCase();
    return lower.endsWith(".mp3") || lower.endsWith(".m4a")
        || lower.endsWith(".flac") || lower.endsWith(".ogg"); // ← add here
}
```

---

### 5. Process files without a prefix (tag-only mode)

If you have already-renamed files that just need tagging, remove the prefix filter from the pipeline in `processDirectory`:

```java
// Remove or comment out this line:
.filter(p -> hasAnyPrefix(p.getFileName().toString()))
```

The tool will then attempt to tag every supported audio file in the folder.

---

### 6. Use `copy` instead of `move` during rename

By default the tool uses `Files.move`, which renames in place. If you want to keep originals untouched and write renamed copies to a separate folder, replace:

```java
Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
```

with:

```java
Path outputDir = Paths.get("/your/output/folder");
Files.copy(source, outputDir.resolve(cleanName), StandardCopyOption.REPLACE_EXISTING);
```

---

## After running — Jellyfin / media server tip

Once tagging is done, trigger a library rescan so your media server picks up the new metadata immediately:

```bash
# Jellyfin
curl -X POST "http://localhost:8096/Library/Refresh" \
  -H "X-Emby-Token: YOUR_API_KEY"
```

---

## Limitations

- Metadata accuracy depends on iTunes Search results. Obscure or regional tracks may not match perfectly.
- The tool processes files in a **flat directory only** — it does not recurse into subfolders. Run it once per folder if needed.
- Internet connection is required for the iTunes lookup and album art download steps.

---

> Note: This project was built with the assistance of an AI agent.
