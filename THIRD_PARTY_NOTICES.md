# Third-party notices

Dogear itself is licensed under the MIT license (see [LICENSE](LICENSE)). It is built
on the libraries below. The licenses were taken from the Maven POM files of the exact
versions in use (`gradle/libs.versions.toml` and their resolved runtime dependencies),
not guessed. Test-only libraries (JUnit, kotlin-test, ktor-client-mock,
ktor-server-test-host, kotlinx-coroutines-test) are not shipped and are listed at the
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
| Jetty ALPN API | 1.1.3.v20160715 | Apache-2.0 or EPL-1.0 (dual) | https://github.com/jetty-project/jetty-alpn-api |
| JetBrains Java Annotations | 23.0.0 | Apache-2.0 | https://github.com/JetBrains/java-annotations |

Logback is used unmodified as a separate library; we use it under the EPL-1.0. Its
source is available at https://github.com/qos-ch/logback.

## Shipped in the Android app (`:app:assembleRelease`)

| Library | Version | License | Link |
| --- | --- | --- | --- |
| AndroidX Core, Activity (Compose), Lifecycle (ViewModel/Runtime Compose), Navigation Compose, DataStore Preferences, SavedState, Startup, Tracing, ProfileInstaller, Annotation, Collection, Emoji2, Autofill, CustomView, Interpolator, VersionedParcelable, Arch Core, Concurrent Futures, Graphics | see `gradle/libs.versions.toml` (Core 1.15.0, Activity 1.9.3, Lifecycle 2.8.7, Navigation 2.8.5, DataStore 1.1.1) | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| Jetpack Compose (runtime, UI, foundation, animation, Material 3, Material Icons Core, ripple) via Compose BOM 2024.12.01 | UI 1.7.6, Material 3 1.3.1 | Apache-2.0 | https://developer.android.com/jetpack/compose |
| Ktor client (core, OkHttp engine, content negotiation, kotlinx.serialization JSON) | 3.0.3 | Apache-2.0 | https://github.com/ktorio/ktor |
| OkHttp (incl. okhttp-sse) | 4.12.0 | Apache-2.0 | https://square.github.io/okhttp/ |
| Okio | 3.9.1 | Apache-2.0 | https://square.github.io/okio/ |
| Kotlin standard library | 2.1.0 | Apache-2.0 | https://github.com/JetBrains/kotlin |
| kotlinx.coroutines (core, android) | 1.9.0 | Apache-2.0 | https://github.com/Kotlin/kotlinx.coroutines |
| kotlinx.serialization (core, JSON) | 1.7.3 | Apache-2.0 | https://github.com/Kotlin/kotlinx.serialization |
| kotlinx-io (core, bytestring) | 0.5.4 | Apache-2.0 | https://github.com/Kotlin/kotlinx-io |
| Guava ListenableFuture | 1.0 | Apache-2.0 | https://github.com/google/guava |
| JetBrains Java Annotations | 23.0.0 | Apache-2.0 | https://github.com/JetBrains/java-annotations |

Not yet included: the Readium Kotlin Toolkit (BSD-3-Clause), Coil and telephoto
(both Apache-2.0) are planned for the readers. They will be added here with their
exact versions and licenses when they are added to the build.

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

| Program | License | How Dogear uses it |
| --- | --- | --- |
| [Audiobookshelf](https://github.com/advplyr/audiobookshelf) | GPL-3.0 | Dogear talks to a separately running Audiobookshelf over its HTTP API. No Audiobookshelf code is copied into or linked with Dogear. |
| [unrar](https://www.rarlab.com/) (RARLAB) | UnRAR license (freeware, not open source: extracting allowed, re-creating the RAR compression algorithm not) | The server calls the external `unrar` program to read CBR (RAR) comics. It is not part of this repository or the APK. The Nix package takes `unrar` from nixpkgs as a runtime dependency (the flake allows exactly this one unfree package); outside Nix you install it yourself or set `UNRAR` to its path. |

## Test-only, not shipped

| Library | Version | License |
| --- | --- | --- |
| JUnit | 4.13.2 | EPL-1.0 |
| kotlin-test | 2.1.0 | Apache-2.0 |
| ktor-client-mock, ktor-server-test-host | 3.0.3 | Apache-2.0 |
| kotlinx-coroutines-test | 1.9.0 | Apache-2.0 |
