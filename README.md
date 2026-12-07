# Cat Disk

Cat Disk maps the files in a folder and helps you review the photos it contains. The catalog and photo analysis
stay on your device.

## Components

- The shared Kotlin app handles scanning, photo review, and storage in the local SQLite catalog.
- The desktop and Android launchers provide folder selection and open source files with read-only access.
- LiteRT-LM runs EmbeddingGemma 2 on the device when you request photo analysis.

## Features

- Browse an interactive sunburst by folder or organization status and inspect the largest entries.
- Review scan coverage, file counts, and free and used space reported by the selected volume.
- Edit photo categories, tags, and series and apply selected changes together in the catalog.
- Build an Android ARM64 APK, an Apple Silicon macOS DMG, or a Windows x64 MSI.
