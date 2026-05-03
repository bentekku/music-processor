package com.musicprocessor;

import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.audio.exceptions.CannotReadException;
import org.jaudiotagger.audio.exceptions.CannotWriteException;
import org.jaudiotagger.audio.exceptions.InvalidAudioFrameException;
import org.jaudiotagger.audio.exceptions.ReadOnlyFileException;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;
import org.jaudiotagger.tag.TagException;
import org.jaudiotagger.tag.images.Artwork;
import org.jaudiotagger.tag.images.ArtworkFactory;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.Scanner;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

public class MusicProcessor {

    // ── Prefixes to strip from downloaded filenames ──────────────────────────
    private static final String[] PREFIXES = {
        "SpotiDown.App -",
        "SpotiDown -",
        "SpotiMate.io -",
        "SpotiMate -",
        "Spotify -"
    };

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.ALWAYS)
        .build();

    // ── ANSI colours for nicer terminal output ────────────────────────────────
    private static final String RESET  = "\u001B[0m";
    private static final String GREEN  = "\u001B[32m";
    private static final String YELLOW = "\u001B[33m";
    private static final String RED    = "\u001B[31m";
    private static final String CYAN   = "\u001B[36m";
    private static final String BOLD   = "\u001B[1m";

    // ─────────────────────────────────────────────────────────────────────────

    public static void main(String[] args) {
        // Silence jaudiotagger's very chatty internal logger
        Logger.getLogger("org.jaudiotagger").setLevel(Level.OFF);

        System.out.println(BOLD + CYAN + "\n  ♪ Music Processor — Rename + Tag + Art\n" + RESET);

        try (Scanner scanner = new Scanner(System.in)) {
            System.out.print("  Enter directory path: ");
            String input = scanner.nextLine().trim();

            // Allow quoted paths and ~ expansion
            input = input.replaceAll("^\"|\"$", "").replace("~", System.getProperty("user.home"));
            Path dirPath = Paths.get(input);

            if (!Files.isDirectory(dirPath)) {
                System.err.println(RED + "  ✗ Not a valid directory: " + dirPath + RESET);
                return;
            }

            processDirectory(dirPath);
        }
    }

    // ── Directory processing ──────────────────────────────────────────────────

    private static void processDirectory(Path dirPath) {
        System.out.println("  Scanning: " + dirPath + "\n");

        try (Stream<Path> fileStream = Files.list(dirPath)) {
            long total = fileStream
                .filter(Files::isRegularFile)
                .filter(p -> isSupportedAudio(p.getFileName().toString()))
                .filter(p -> hasAnyPrefix(p.getFileName().toString()))
                .map(MusicProcessor::processFile)
                .filter(Boolean::booleanValue)
                .count();

            System.out.println("\n" + BOLD + GREEN + "  ✓ Done! " + total + " file(s) processed." + RESET + "\n");

        } catch (IOException e) {
            System.err.println(RED + "  ✗ Error reading directory: " + e.getMessage() + RESET);
        }
    }

    private static boolean isSupportedAudio(String name) {
        String lower = name.toLowerCase();
        return lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".flac");
    }

    private static boolean hasAnyPrefix(String fileName) {
        return Arrays.stream(PREFIXES).anyMatch(fileName::startsWith);
    }

    // ── Per-file pipeline ─────────────────────────────────────────────────────

    /**
     * Full pipeline for a single file:
     *   1. Strip the downloader prefix and rename the file
     *   2. Parse artist / title from the clean filename
     *   3. Query iTunes Search API for metadata
     *   4. Embed ID3 tags + album art via JAudioTagger
     */
    private static boolean processFile(Path source) {
        String oldName = source.getFileName().toString();

        // ── Step 1: strip prefix ──
        Optional<String> matchedPrefix = Arrays.stream(PREFIXES)
            .filter(oldName::startsWith)
            .findFirst();

        if (matchedPrefix.isEmpty()) return false;

        String cleanName = oldName.substring(matchedPrefix.get().length()).trim();
        Path target = source.resolveSibling(cleanName);

        System.out.println(CYAN + "  [→] " + RESET + oldName);
        System.out.println("      Renamed to: " + BOLD + cleanName + RESET);

        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            System.err.println(RED + "      ✗ Rename failed: " + e.getMessage() + RESET);
            return false;
        }

        // ── Step 2: parse artist & title ──
        // Expected pattern after stripping prefix: "Artist - Title.mp3"
        // Falls back to treating the whole name as the title if no " - " found.
        String extension  = cleanName.substring(cleanName.lastIndexOf('.'));
        String nameNoExt  = cleanName.substring(0, cleanName.lastIndexOf('.'));
        String artist     = "";
        String title      = nameNoExt;

        if (nameNoExt.contains(" - ")) {
            int sep = nameNoExt.indexOf(" - ");
            artist  = nameNoExt.substring(0, sep).trim();
            title   = nameNoExt.substring(sep + 3).trim();
        }

        // ── Step 3: fetch metadata ──
        System.out.println("      Searching:   " + (artist.isEmpty() ? title : artist + " – " + title));
        Optional<JSONObject> metaOpt = fetchFromItunes(artist, title);

        if (metaOpt.isEmpty()) {
            System.out.println(YELLOW + "      ⚠ No metadata found — file renamed only." + RESET);
            return true; // partial success: at least renamed
        }

        // ── Step 4: embed tags ──
        embedTags(target.toFile(), metaOpt.get(), extension);
        return true;
    }

    // ── iTunes Search API ─────────────────────────────────────────────────────

    /**
     * Queries the iTunes Search API. No API key required.
     * Returns the best-matching track result as a raw JSONObject.
     */
    private static Optional<JSONObject> fetchFromItunes(String artist, String title) {
        try {
            String query   = artist.isEmpty() ? title : artist + " " + title;
            String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
            String url     = "https://itunes.apple.com/search"
                           + "?term=" + encoded
                           + "&media=music&entity=song&limit=5";

            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("User-Agent", "MusicProcessor/1.0")
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();

            HttpResponse<String> resp = HTTP_CLIENT.send(req, HttpResponse.BodyHandlers.ofString());

            if (resp.statusCode() != 200) {
                System.err.println(YELLOW + "      ⚠ iTunes returned HTTP " + resp.statusCode() + RESET);
                return Optional.empty();
            }

            JSONObject body    = new JSONObject(resp.body());
            JSONArray  results = body.getJSONArray("results");

            if (results.isEmpty()) return Optional.empty();

            // If we have an artist hint, prefer the result whose artistName best matches
            if (!artist.isEmpty()) {
                for (int i = 0; i < results.length(); i++) {
                    JSONObject r = results.getJSONObject(i);
                    if (r.optString("artistName", "").toLowerCase()
                          .contains(artist.toLowerCase())) {
                        return Optional.of(r);
                    }
                }
            }

            return Optional.of(results.getJSONObject(0));

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            System.err.println(RED + "      ✗ iTunes API error: " + e.getMessage() + RESET);
            return Optional.empty();
        }
    }

    // ── Tag embedding ─────────────────────────────────────────────────────────

    private static void embedTags(File file, JSONObject meta, String extension) {
        try {
            AudioFile audioFile = AudioFileIO.read(file);
            Tag tag = audioFile.getTagOrCreateAndSetDefault();

            // ── Text fields ──
            String trackName   = meta.optString("trackName",      "");
            String artistName  = meta.optString("artistName",     "");
            String albumName   = meta.optString("collectionName", "");
            String genre       = meta.optString("primaryGenreName", "");
            String releaseDate = meta.optString("releaseDate",    "");
            int    trackNum    = meta.optInt("trackNumber",  0);
            int    trackTotal  = meta.optInt("trackCount",   0);
            int    discNum     = meta.optInt("discNumber",   0);

            setTag(tag, FieldKey.TITLE,   trackName);
            setTag(tag, FieldKey.ARTIST,  artistName);
            setTag(tag, FieldKey.ALBUM,   albumName);
            setTag(tag, FieldKey.GENRE,   genre);

            if (releaseDate.length() >= 4)
                setTag(tag, FieldKey.YEAR, releaseDate.substring(0, 4));

            if (trackNum > 0)
                setTag(tag, FieldKey.TRACK,
                    trackTotal > 0 ? trackNum + "/" + trackTotal : String.valueOf(trackNum));

            if (discNum > 0)
                setTag(tag, FieldKey.DISC_NO, String.valueOf(discNum));

            // ── Album art ──
            String artUrl = meta.optString("artworkUrl100", "");
            if (!artUrl.isEmpty()) {
                // iTunes trick: bump thumbnail URL to 600×600
                // "100x100bb.jpg" → "600x600bb.jpg"
                artUrl = artUrl.replaceAll("\\d+x\\d+bb", "600x600bb");

                Optional<byte[]> artBytes = fetchBytes(artUrl);
                if (artBytes.isPresent()) {
                    Artwork artwork = ArtworkFactory.getNew();
                    artwork.setBinaryData(artBytes.get());
                    artwork.setMimeType("image/jpeg");
                    artwork.setPictureType(3); // 3 = Front Cover (ID3 spec)
                    tag.deleteArtworkField();
                    tag.addField(artwork);
                    System.out.println(GREEN + "      ✓ Album art embedded" + RESET);
                } else {
                    System.out.println(YELLOW + "      ⚠ Album art fetch failed" + RESET);
                }
            }

            audioFile.commit();

            System.out.println(GREEN + "      ✓ Tags written: "
                + BOLD + artistName + " – " + trackName + RESET
                + GREEN + " [" + albumName + ", " + releaseDate.substring(0, Math.min(4, releaseDate.length())) + "]"
                + RESET);

        } catch (CannotReadException | TagException | ReadOnlyFileException
               | InvalidAudioFrameException | CannotWriteException | IOException e) {
            System.err.println(RED + "      ✗ Tag write failed: " + e.getMessage() + RESET);
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Safely sets a tag field, silently skipping unsupported keys (e.g. FLAC vs MP3). */
    private static void setTag(Tag tag, FieldKey key, String value) {
        if (value == null || value.isBlank()) return;
        try {
            tag.setField(key, value);
        } catch (Exception ignored) { }
    }

    /** Downloads raw bytes from a URL. Returns empty if anything goes wrong. */
    private static Optional<byte[]> fetchBytes(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();

            HttpResponse<byte[]> resp = HTTP_CLIENT.send(req, HttpResponse.BodyHandlers.ofByteArray());
            return resp.statusCode() == 200
                ? Optional.of(resp.body())
                : Optional.empty();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
