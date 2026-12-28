# Third-party notices

Liber itself is licensed under the MIT license (see [LICENSE](LICENSE)). It is built
on the libraries below. The licenses were taken from the Maven POM files of the exact
versions in use (`gradle/libs.versions.toml` and their resolved runtime dependencies),
not guessed. Test-only libraries (JUnit, kotlin-test, ktor-client-mock,
ktor-server-test-host, kotlinx-coroutines-test, Robolectric, work-testing) are not shipped and are listed at the
end for completeness.

## Shipped in the server (`nix build .#server`, `:server:installDist`)

| Library | Version | License | Link |
| --- | --- | --- | --- |
| Ktor (server core, Netty engine, content negotiation, status pages; client core, CIO, content negotiation; kotlinx.serialization JSON) | 3.0.3 | Apache-2.0 | https://github.com/ktorio/ktor |
| Netty (buffer, codec, codec-http, codec-http2, common, handler, resolver, transport, native epoll/kqueue) | 4.1.116.Final | Apache-2.0 | https://netty.io |
| Kotlin standard library, kotlin-reflect | 2.1.0, 2.0.21 | Apache-2.0 | https://github.com/JetBrains/kotlin |
| kotlinx.coroutines (core, slf4j) | 1.9.0 | Apache-2.0 | https://github.com/Kotlin/kotlinx.coroutines |
| kotlinx.serialization (core, JSON) | 1.7.3 | Apache-2.0 | https://github.com/Kotlin/kotlinx.serialization |
| kotlinx-io (core, bytestring) | 0.5.4 | Apache-2.0 | https://github.com/Kotlin/kotlinx-io |
| Logback (classic, core) | 1.5.12 | EPL-1.0 or LGPL-2.1 (dual) | https://logback.qos.ch |
| SLF4J API | 2.0.16 | MIT | https://www.slf4j.org |
| TwelveMonkeys ImageIO (imageio-webp, imageio-core, imageio-metadata, common-lang, common-io, common-image) | 3.12.0 | BSD-3-Clause | https://github.com/haraldk/TwelveMonkeys |
| Typesafe Config | 1.4.3 | Apache-2.0 | https://github.com/lightbend/config |
| Jansi | 2.4.1 | Apache-2.0 | https://github.com/fusesource/jansi |
| SQLite JDBC (org.xerial:sqlite-jdbc, with bundled native SQLite) | 3.55.0.0 | Apache-2.0; parts from Zentus under BSD-2-Clause (see below); SQLite itself is public domain | https://github.com/xerial/sqlite-jdbc |
| jsoup | 1.24.1 | MIT | https://jsoup.org |
| Jetty ALPN API | 1.1.3.v20160715 | Apache-2.0 or EPL-1.0 (dual) | https://github.com/jetty-project/jetty-alpn-api |
| JetBrains Java Annotations | 23.0.0 | Apache-2.0 | https://github.com/JetBrains/java-annotations |

Logback is used unmodified as a separate library; we use it under the EPL-1.0. Its
source is available at https://github.com/qos-ch/logback.

SQLite JDBC ships `META-INF/maven/org.xerial/sqlite-jdbc/LICENSE.zentus` for the code it
took over from the Zentus SQLite JDBC driver; its BSD terms ask binary redistributions to
reproduce this notice:

> Copyright (c) 2006, David Crawshaw. All rights reserved.
>
> Redistribution and use in source and binary forms, with or without modification, are
> permitted provided that the following conditions are met:
>
> 1. Redistributions of source code must retain the above copyright notice, this list of
>    conditions and the following disclaimer.
> 2. Redistributions in binary form must reproduce the above copyright notice, this list of
>    conditions and the following disclaimer in the documentation and/or other materials
>    provided with the distribution.
>
> THIS SOFTWARE IS PROVIDED BY THE REGENTS AND CONTRIBUTORS ``AS IS'' AND ANY EXPRESS OR
> IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF
> MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE
> REGENTS OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY,
> OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
> SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
> THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE
> OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
> POSSIBILITY OF SUCH DAMAGE.

## Shipped in the Android app (`:app:assembleRelease`)

| Library | Version | License | Link |
| --- | --- | --- | --- |
| AndroidX Core, Activity (Compose), Lifecycle (ViewModel/Runtime Compose, LiveData), Navigation Compose, DataStore Preferences, Fragment (incl. Fragment Compose), AppCompat, ConstraintLayout, RecyclerView, ViewPager, WebKit, Browser, Media, Media3 (ExoPlayer, Session, DataSource OkHttp, Common, Container, Database, DataSource, Decoder, Extractor), Legacy Support, ViewBinding and their small support modules, SavedState, Startup, Tracing, ProfileInstaller, Annotation, Collection, Emoji2, Autofill, CustomView, Interpolator, VersionedParcelable, Arch Core, Concurrent Futures, Graphics, Room (runtime, ktx, common), SQLite (sqlite, sqlite-framework), WorkManager (work-runtime, work-runtime-ktx) | see `gradle/libs.versions.toml` (Core 1.16.0, Activity 1.9.3, Lifecycle 2.9.0, Navigation 2.8.5, Fragment 1.8.7, Media3 1.9.5, DataStore 1.1.1, Room 2.6.1, SQLite 2.4.0, WorkManager 2.10.0) | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| Jetpack Compose (runtime, UI, foundation, animation, Material 3, Material Icons Core, ripple) via Compose BOM 2025.06.01 | UI 1.8.3, Material 3 1.3.2 | Apache-2.0 | https://developer.android.com/jetpack/compose |
| Ktor client (core, OkHttp engine, content negotiation, kotlinx.serialization JSON) | 3.0.3 | Apache-2.0 | https://github.com/ktorio/ktor |
| OkHttp (incl. okhttp-sse) | 4.12.0 | Apache-2.0 | https://square.github.io/okhttp/ |
| Okio | 3.9.1 | Apache-2.0 | https://square.github.io/okio/ |
| Kotlin standard library | 2.1.21 | Apache-2.0 | https://github.com/JetBrains/kotlin |
| kotlinx.coroutines (core, android, guava) | 1.10.2 | Apache-2.0 | https://github.com/Kotlin/kotlinx.coroutines |
| kotlinx.serialization (core, JSON) | 1.8.1 | Apache-2.0 | https://github.com/Kotlin/kotlinx.serialization |
| kotlinx-io (core, bytestring) | 0.5.4 | Apache-2.0 | https://github.com/Kotlin/kotlinx-io |
| Guava ListenableFuture | 1.0 | Apache-2.0 | https://github.com/google/guava |
| JetBrains Java Annotations | 23.0.0 | Apache-2.0 | https://github.com/JetBrains/java-annotations |
| Coil (compose, network OkHttp) | 3.2.0 | Apache-2.0 | https://github.com/coil-kt/coil |
| telephoto (zoomable-image-coil3) | 0.16.0 | Apache-2.0 | https://github.com/saket/telephoto |
| Readium Kotlin Toolkit (shared, streamer, navigator, adapter-pdfium, adapter-pdfium-document, adapter-pdfium-navigator) | 3.1.2 | BSD-3-Clause | https://github.com/readium/kotlin-toolkit |
| PdfiumAndroid (fork marain87, from JitPack) | 1.9.8 | Apache-2.0; contains PDFium (BSD-3-Clause) | https://github.com/marain87/PdfiumAndroid |
| AndroidPdfViewer (fork marain87, from JitPack) | 3.2.8 | Apache-2.0 | https://github.com/marain87/AndroidPdfViewer |
| Guava | 33.3.1-android | Apache-2.0 | https://github.com/google/guava |
| Timber | 5.0.1 | Apache-2.0 | https://github.com/JakeWharton/timber |
| jsoup | 1.18.1 | MIT | https://jsoup.org |
| kotlinx-datetime | 0.7.1 | Apache-2.0 | https://github.com/Kotlin/kotlinx-datetime |
| Kotlin reflect | 2.1.21 | Apache-2.0 | https://github.com/JetBrains/kotlin |
| Koi (core) | 0.5.5 | Apache-2.0 | https://github.com/mcxiaoke/kotlin-koi |
| desugar_jdk_libs (Java library desugaring, compiled into the APK) | 2.1.5 | GPL-2.0 with the Classpath Exception | https://github.com/google/desugar_jdk_libs |

The PdfiumAndroid and AndroidPdfViewer POMs on JitPack state no license (PdfiumAndroid
says "Other"); the licenses above are taken from the LICENSE files in their GitHub
repositories. PdfiumAndroid's LICENSE combines the Apache-2.0 text for the Java/JNI
binding with the BSD-3-Clause license of the bundled PDFium library. desugar_jdk_libs
is OpenJDK library code under the GPL with the Classpath Exception, which permits
linking it into an application under other terms.

Readium also bundles two fonts in the APK (`assets/readium/readium-css/fonts/`):
AccessibleDfA (Orange) and iA Writer Duospace (based on IBM Plex), both under the SIL
Open Font License 1.1; their license texts ship next to the font files.

## Apache-2.0 NOTICE files

Section 4(d) of the Apache License 2.0 requires passing on the NOTICE file of a work
if it has one. We checked the shipped JAR files and the release APK for NOTICE files; the only one
found is OkHttp's below. Netty's project NOTICE applies as well. Both are reproduced
here:

**Netty** (from https://github.com/netty/netty/blob/4.1/NOTICE.txt):

> The Netty Project
>
> Please visit the Netty web site for more information: https://netty.io/
>
> Copyright 2014 The Netty Project
>
> The Netty Project licenses this file to you under the Apache License, version 2.0.

Netty's NOTICE file also lists the third-party code that Netty itself contains, with
their licenses; see the link above for the full list.

**OkHttp** ships `okhttp3/internal/publicsuffix/NOTICE`:

> Note that publicsuffixes.gz is compiled from The Public Suffix List:
> https://publicsuffix.org/list/public_suffix_list.dat
>
> It is subject to the terms of the Mozilla Public License, v. 2.0:
> https://mozilla.org/MPL/2.0/

## Programs used at runtime, not shipped

| Program | License | How Liber uses it |
| --- | --- | --- |
| [Audiobookshelf](https://github.com/advplyr/audiobookshelf) | GPL-3.0 | Liber talks to a separately running Audiobookshelf over its HTTP API. No Audiobookshelf code is copied into or linked with Liber. |
| [Open Library](https://openlibrary.org) | Data CC0 | The server queries the public Open Library API for book suggestions (title, author, subjects). The data is CC0. Covers do not come from Open Library; they still come through Shelfmark. |
| [unrar](https://www.rarlab.com/) (RARLAB) | UnRAR license (freeware, not open source: extracting allowed, re-creating the RAR compression algorithm not) | The server calls the external `unrar` program to read CBR (RAR) comics. It is not part of this repository or the APK. The Nix package takes `unrar` from nixpkgs as a runtime dependency (the flake allows exactly this one unfree package); outside Nix you install it yourself or set `UNRAR` to its path. |

## Test-only, not shipped

| Library | Version | License |
| --- | --- | --- |
| JUnit | 4.13.2 | EPL-1.0 |
| kotlin-test | 2.1.0 | Apache-2.0 |
| ktor-client-mock, ktor-server-test-host | 3.0.3 | Apache-2.0 |
| kotlinx-coroutines-test | 1.9.0 | Apache-2.0 |
| Robolectric | 4.14.1 | MIT |
| AndroidX WorkManager Testing (work-testing) | 2.10.0 | Apache-2.0 |
