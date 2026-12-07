# Deep Zoom

An Android viewer for very large JPEG and PNG images: hundreds of megapixels to gigapixels. It works like Google Earth. The first time a picture is opened, Deep Zoom cuts it into a **tile pyramid**: the full-resolution image plus versions at ½, ¼, ⅛ … size, each cut into 512-pixel tiles. After that the viewer only loads the tiles for the part of the picture on screen, at the zoom level you're looking at. So it opens instantly and stays smooth however big the image is.

Fully offline (no internet permission). Package `com.ekerins.deepzoom`, for the Galaxy S25 FE and Galaxy Tab S6 (Android 10+, 64-bit ARM).

## Install

Download **DeepZoom.apk** from the latest release on the Releases page and open it on the phone or tablet. Every push to `main` builds a new release, signed with the same key (`app/deepzoom.jks`), so updates install over the old version.

## Using it

- **Open image** picks a JPEG or PNG (bottom right on a phone; in the top bar on a tablet, clear of the taskbar). You can also send one from a gallery or file manager with **Share** or **Open with → Deep Zoom**.
- **First open:** an Opening screen appears the moment you choose a picture. Tiles are then built on the phone, with no PC, and a progress screen shows the percentage, time left, rows read, tiles made and speed. Building carries on if you leave the app: a notification shows progress (with Cancel) and says when the picture is ready. Pictures queue if you open several.
- **Viewer:**
  - Pinch to zoom; drag and fling to pan; double-tap zooms ×2.5 (double-tap at maximum zoom returns to the whole picture).
  - A single tap hides or shows the controls and the system bars.
  - **Swipe between pictures:** at Fit (whole picture in view), swipe left for the next picture in the library and right for the previous one. The next picture slides in as you drag; a short, quick flick is enough. At the first or last picture the swipe springs back. When zoomed in, dragging pans as usual. The order is the library's order (which you can rearrange by dragging).
  - **Fit** shows the whole picture; **100%** shows one image pixel per screen pixel. Zoom goes up to 800%, and above 200% pixels are drawn sharp, not smoothed.
  - The bottom-left readout shows the zoom and which pyramid level is on screen.
  - When zoomed in, an overview map (top right) outlines the visible area. Tap or drag on it to move.
  - Coarse tiles fill in first and sharper ones replace them as they load, centre first.
  - EXIF orientation is respected (JPEG and PNG), read by the decoder in the same pass as the pixels.
  - **Adjust** (bottom bar) opens a panel of chips: **Brightness, Contrast, Gamma, Black point, White point**. Tap a chip to show its slider; the whole picture (and the overview map) changes live as you drag. Black and white points show a histogram of the picture with the current levels marked. Changed controls are marked in amber; **Reset** resets one, **Reset all** resets everything. Settings are remembered per picture. Back closes the panel.
- **Library:** every picture opened before, with a thumbnail, size and megapixels. **Rearrange** by long-pressing a card until it lifts, then dragging it to a new place (the list scrolls when you hold it near the top or bottom). The order is saved and is also the order for swiping in the viewer; new pictures go at the top, and opening a picture doesn't move it. A long press without dragging, or ⋮, gives **Details** (type, file size, tiles, levels, build time) and **Remove tiles**. ⋮ at the top gives **Delete all tiles**. Your original pictures are never changed. A picture is recognised by its name, size and date, so it opens instantly however you reach it.

## How it works

- **Native builder** (`app/src/main/cpp`, C):
  - Streams the image top to bottom in a single pass, so memory use depends on the image's width, not its area: about 80 MB for a 16,000-pixel-wide picture.
  - JPEGs are decoded with libjpeg-turbo (NEON SIMD); PNGs with its own streaming decoder on zlib, covering every colour type and bit depth, palettes and transparency.
  - Each level is made from the one below with a 2×2 average on premultiplied RGBA.
  - Tiles are encoded on all but one CPU core: JPEG quality 90 with no chroma subsampling (so colour detail such as star colours stays sharp), or PNG for tiles that contain transparency. They go into one `tiles.pack` file with a `tiles.index` (layout described in `builder.h`), stored in the app's private storage.
- **Exceptions:**
  - Progressive JPEGs have to be decoded completely before tiling starts, which takes longer and needs more memory.
  - Interlaced PNGs are decoded whole first (up to a memory limit).
  - Very wide images (more than about 100,000 pixels across) may be refused for lack of memory.
- **Viewer** (Kotlin/Compose over OpenGL ES 2): picks the coarsest level whose pixels are still at least as fine as the screen's. Tiles are decoded on 3 background threads and uploaded as GPU textures (a few per frame, LRU texture budget); the coarsest levels stay resident so there are never blank areas.
- **Adjustments** run in a fragment shader on every pixel: black/white point → gamma (out = in^(1/γ)) → contrast about mid-grey → brightness, clamped, on un-premultiplied colour. A shader was used because Android's ColorMatrix can't do gamma, and AGSL needs Android 13 (the Tab S6 runs 12).

## Testing checklist (on the device)

1. Install the APK. The icon (a magnifier over a tile grid) appears, and the library shows the empty-state text.
2. Open a small JPEG (a phone photo). It should go straight to the picture with no progress screen. Pinch, pan, fling, double-tap, Fit and 100% should all work.
3. Open a very large JPEG (e.g. a 100 MP+ panorama or mosaic):
   - The progress screen appears with percentage, time left, rows, tiles and speed.
   - The screen stays on, and the picture opens when building finishes.
   - Note the build time from **Details**.
4. Start another large build, press Home and pull down the notifications. Progress should update, and **Cancel** should work. Build again, leave the app, and check that a "Ready to view" notification opens the picture.
5. Zoom right in on the large image:
   - Tiles should sharpen quickly, centre first, with no blank squares.
   - The readout should reach "Level 1 (full detail)".
   - The overview map should appear and respond to tap and drag.
   - Above 200% the pixels should be crisp squares.
6. Open a large PNG, including one with transparency.
7. Open a photo taken in portrait. It should be upright, including its library thumbnail.
8. Reopen a picture from the library and through Share. It should open instantly with no rebuild.
9. Rotate the phone in the viewer: the same spot should stay centred.
10. On the Tab S6 in landscape, check that the library grid shows more columns and the viewer fills the screen.
11. **Remove tiles** and **Delete all tiles** should free space (shown at the bottom of the library).
12. **Swipe:** at Fit, swipe left and right through the library. The next picture follows your finger and opens without a black flash; it stops at both ends. Zoomed in, a sideways drag pans instead. Two fingers mid-swipe turn it into a pinch.
13. **Rearrange:** long-press a card, drag it to another place and let go. The other cards move aside; the new order stays after closing the app, and swiping in the viewer follows it. Drag to the bottom of a long library: it scrolls. A long press without moving opens the menu; a tap still opens the picture; scrolling still works.
14. **Adjust:** tap each chip, drag its slider and check the picture changes live while zoomed in and while panning. Black/white point show a histogram. Reset and Reset all work. Leave and reopen the picture: settings are kept.

## Building

GitHub Actions does everything on each push to `main`:

- builds and tests the native builder on Linux (`tools/native-test`);
- runs the Kotlin unit tests;
- builds the signed release APK and publishes it as release `v1.0.<run>`.

Release builds are shrunk with R8, which removes unused library code: the APK is about 2.5 MB rather than 19.6 MB, and installs several times faster. (On a test emulator, compiling at install time took 4–5 s instead of 21 s.)

To build locally, clone with `--recursive` (libjpeg-turbo is a submodule), then run `./gradlew assembleRelease` with the Android SDK, NDK 27.2 and CMake 3.22.1 installed.

Native tests on a Linux PC:

```
cmake -S tools/native-test -B build-host -G Ninja [-DSANITIZE=ON] && cmake --build build-host
python3 tools/native-test/run_tests.py build-host/dztest
```

The tests check the decoders against independently computed pixels (every PNG colour type, bit depth, filter and interlacing, plus baseline, progressive, greyscale and CMYK JPEGs). They also check every pyramid level, reassembled from its tiles, against a reference pyramid, and they cover corrupt and truncated files and cancelling. They pass cleanly under AddressSanitizer and UBSan.

Emulator testing: debug builds include a small harness (`app/src/debug`) that takes in-app screenshots and replays taps, drags and pinches through broadcasts (see `DebugHarness.kt`). Build with `./gradlew assembleDebug -PextraAbi=x86_64` for an x86_64 emulator. Release builds don't contain it.

**Keep this repo private:** anyone with the signing key could sign a fake update.

## Credits

- [libjpeg-turbo](https://libjpeg-turbo.org) (IJG and BSD-style licences), included as a git submodule.
- zlib, from the Android system.
