# Third-party notices

Liber itself is licensed under the MIT license (see [LICENSE](LICENSE)). It is built
on the libraries below. The licenses were taken from the Maven POM files of the exact
versions in use (`gradle/libs.versions.toml` and their resolved runtime dependencies),
not guessed. Test-only libraries (JUnit, kotlin-test, ktor-client-mock,
ktor-server-test-host, kotlinx-coroutines-test, Robolectric, work-testing; for the web
Vitest, Testing Library, jsdom, svelte-check, TypeScript and the Vite build tools) are not
shipped and are listed at the end for completeness.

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
| TwelveMonkeys ImageIO (imageio-webp, imageio-jpeg, imageio-core, imageio-metadata, common-lang, common-io, common-image) | 3.15.3 | BSD-3-Clause | https://github.com/haraldk/TwelveMonkeys |
| Apache PDFBox (pdfbox, pdfbox-io, fontbox) | 3.0.8 | Apache-2.0; bundled parts under their own terms (see below) | https://pdfbox.apache.org |
| Apache Commons Logging (used by PDFBox) | 1.4.0 | Apache-2.0 | https://commons.apache.org/proper/commons-logging/ |
| Typesafe Config | 1.4.3 | Apache-2.0 | https://github.com/lightbend/config |
| Jansi | 2.4.1 | Apache-2.0 | https://github.com/fusesource/jansi |
| SQLite JDBC (org.xerial:sqlite-jdbc, with bundled native SQLite) | 3.55.0.0 | Apache-2.0; parts from Zentus under BSD-2-Clause (see below); SQLite itself is public domain | https://github.com/xerial/sqlite-jdbc |
| jsoup | 1.24.1 | MIT | https://jsoup.org |
| Password4j | 1.8.4 | Apache-2.0 | https://github.com/Password4j/password4j |
| Jetty ALPN API | 1.1.3.v20160715 | Apache-2.0 or EPL-1.0 (dual) | https://github.com/jetty-project/jetty-alpn-api |
| JetBrains Java Annotations | 23.0.0 | Apache-2.0 | https://github.com/JetBrains/java-annotations |

Logback is used unmodified as a separate library; we use it under the EPL-1.0. Its
source is available at https://github.com/qos-ch/logback.

PDFBox bundles third-party parts whose licenses are listed in the `META-INF/LICENSE`
file of `pdfbox-3.0.8.jar` (shipped unchanged with the JAR): code from the original
PDFBox project (BSD-3-Clause), the Adobe Font Metrics of the 14 PDF core fonts and the
Adobe Glyph List (Adobe, permissive), the Liberation Sans font (SIL Open Font License
1.1), Unicode data files (Unicode license), parts of TwelveMonkeys ImageIO
(BSD-3-Clause) and a CMYK ICC profile (CC0-1.0). FontBox and pdfbox-io carry the same
Apache-2.0 text in their JARs. Their NOTICE files are reproduced below under
«Apache-2.0 NOTICE files».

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

## Shipped in the web interface (`nix build .#web`)

The web interface is built with Vite into static files (`LIBER_WEB_DIR`) that the
server hands to the browser. The table below is the complete runtime dependency tree
of `web/package.json` (`npm ls --omit=dev --all`), printed by
`node web/scripts/lizenzen.mjs`; the license is read from each package's own
`package.json`.

| Package | Version | License | Link |
| --- | --- | --- | --- |
| @jridgewell/gen-mapping | 0.3.13 | MIT | https://github.com/jridgewell/sourcemaps/tree/main/packages/gen-mapping |
| @jridgewell/remapping | 2.3.5 | MIT | https://github.com/jridgewell/sourcemaps/tree/main/packages/remapping |
| @jridgewell/resolve-uri | 3.1.3 | MIT | https://github.com/jridgewell/resolve-uri |
| @jridgewell/sourcemap-codec | 1.6.0 | MIT | https://github.com/jridgewell/sourcemaps/tree/main/packages/sourcemap-codec |
| @jridgewell/trace-mapping | 0.3.31 | MIT | https://github.com/jridgewell/sourcemaps/tree/main/packages/trace-mapping |
| @napi-rs/canvas | 1.2.1 | MIT | https://github.com/Brooooooklyn/canvas |
| @napi-rs/canvas-linux-x64-gnu | 1.2.1 | MIT | https://github.com/Brooooooklyn/canvas |
| @readium/decorator | 1.4.6 | BSD-3-Clause | https://github.com/readium/ts-toolkit |
| @readium/guided-navigation | 1.7.0 | BSD-3-Clause | https://github.com/readium/ts-toolkit |
| @readium/helpers | 1.3.0 | BSD-3-Clause | https://github.com/readium/ts-toolkit |
| @readium/navigator | 2.19.1 | BSD-3-Clause | https://github.com/readium/ts-toolkit |
| @readium/navigator-html-injectables | 2.11.3 | BSD-3-Clause | https://github.com/readium/ts-toolkit |
| @readium/shared | 2.11.0 | BSD-3-Clause | https://github.com/readium/ts-toolkit |
| @readium/speech | 0.27.0 | BSD-3-Clause | https://readium.org/speech/ |
| @sveltejs/acorn-typescript | 1.0.13 | MIT | https://github.com/sveltejs/acorn-typescript#readme |
| @types/estree | 1.0.11 | MIT | https://github.com/DefinitelyTyped/DefinitelyTyped/tree/master/types/estree |
| acorn | 8.19.2 | MIT | https://github.com/acornjs/acorn |
| aria-query | 5.3.1 | Apache-2.0 | https://github.com/A11yance/aria-query#readme |
| axobject-query | 4.1.0 | Apache-2.0 | https://github.com/A11yance/axobject-query#readme |
| css-selector-generator | 3.9.5 | MIT | https://github.com/fczbkk/css-selector-generator/ |
| devalue | 6.0.4 | MIT | https://github.com/sveltejs/devalue |
| esm-env | 1.2.2 | MIT | https://github.com/benmccann/esm-env |
| esrap | 2.4.2 | MIT | https://github.com/sveltejs/esrap |
| i18next | 26.7.2 | MIT | https://www.i18next.com |
| is-reference | 3.0.3 | MIT | https://github.com/Rich-Harris/is-reference#readme |
| locate-character | 3.0.0 | MIT | https://gitlab.com/Rich-Harris/locate-character#README |
| magic-string | 0.30.21 | MIT | https://github.com/Rich-Harris/magic-string |
| pdfjs-dist | 6.5.438 | Apache-2.0 | https://mozilla.github.io/pdf.js/ |
| svelte | 5.63.0 | MIT | https://svelte.dev |
| typescript | 6.0.3 | Apache-2.0 | https://www.typescriptlang.org/ |
| user-agent-data-types | 0.4.3 | MIT | https://github.com/lukewarlow/user-agent-data-types |
| zimmerframe | 1.1.5 | MIT | https://github.com/sveltejs/zimmerframe |

Not everything in that tree ends up in the files the browser gets. Vite bundles only
code that is imported. Actually shipped are:

- **Svelte** (runtime only), MIT
- **Readium TypeScript toolkit**: `@readium/navigator`, `@readium/shared`,
  `@readium/navigator-html-injectables`, `@readium/helpers`, `@readium/decorator`,
  `@readium/guided-navigation`, all BSD-3-Clause, https://github.com/readium/ts-toolkit.
  `@readium/navigator` contains **Readium CSS** 2.0.5 (`@readium/css`, BSD-3-Clause,
  https://github.com/readium/css; its copyright header stays in the shipped CSS) and
  `path-browserify` 1.0.1 (MIT).
  Code copied into the Readium packages: `text-fragments-polyfill` 6.7.0 (Apache-2.0,
  Copyright 2020 Google LLC, https://github.com/GoogleChromeLabs/text-fragments-polyfill)
  in `@readium/helpers`; the anchoring code of the Hypothesis client (BSD-2-Clause,
  https://github.com/hypothesis/client) and `approx-string-match` (MIT, Copyright (c)
  2020 Robert Knight, https://github.com/robertknight/approx-string-match-js) in
  `@readium/navigator-html-injectables`.
- **css-selector-generator** (MIT, Copyright (c) 2018 Riki Fridrich), used by Readium
- **pdfjs-dist** (PDF.js), Apache-2.0, https://github.com/mozilla/pdf.js, plus its
  data files in `pdfjs/`, each shipped with its license file next to it:
  - `cmaps/`: Adobe CMaps (BSD-3-Clause, Adobe Systems), `cmaps/LICENSE`
  - `standard_fonts/`: Foxit fonts from PDFium (BSD-3-Clause), `LICENSE_FOXIT`;
    Liberation fonts (GPL-2.0 with the font exception, Red Hat), `LICENSE_LIBERATION`
  - `wasm/`: JBIG2 decoder from PDFium (BSD-3-Clause), OpenJPEG (BSD-2-Clause), qcms
    (MIT), QuickJS (MIT), with the PDF.js wrappers (Apache-2.0, BSD-3-Clause, MIT); one
    `LICENSE_*` file each
  - `iccs/`: ICC profile (CC0-1.0), `iccs/LICENSE`
- **Material Symbols** (icons, Outlined), Apache-2.0,
  https://github.com/google/material-design-icons. A few icons are embedded as SVG
  paths in `web/src/lib/ui/Symbol.svelte`; no web font is loaded.

Not shipped: the Svelte compiler and its helpers (`acorn`, `@sveltejs/acorn-typescript`,
`esrap`, `magic-string`, `zimmerframe`, `locate-character`, `is-reference`, `aria-query`,
`axobject-query`, `devalue`, `esm-env`, `@jridgewell/*`, `@types/estree`) only run at
build time. `@napi-rs/canvas` is an optional Node.js-only dependency of PDF.js and is
not bundled. `@readium/speech` with `i18next` (and `typescript`, an optional peer of
i18next) is not imported and does not end up in the bundle.

The Readium packages carry this license (copied from `@readium/navigator/LICENSE`;
`@readium/shared` and the other Readium packages have the same text):

> BSD 3-Clause License
>
> Copyright (c) 2022, Readium Foundation
>
> Redistribution and use in source and binary forms, with or without
> modification, are permitted provided that the following conditions are met:
>
> 1. Redistributions of source code must retain the above copyright notice, this
>    list of conditions and the following disclaimer.
>
> 2. Redistributions in binary form must reproduce the above copyright notice,
>    this list of conditions and the following disclaimer in the documentation
>    and/or other materials provided with the distribution.
>
> 3. Neither the name of the copyright holder nor the names of its
>    contributors may be used to endorse or promote products derived from
>    this software without specific prior written permission.
>
> THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
> AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
> IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
> DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
> FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
> DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
> SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
> CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
> OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
> OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

The anchoring code of the Hypothesis client in `@readium/navigator-html-injectables`
(`src/vendor/hypothesis/`, copied from hypothesis/client at commit `529a0f8e`) carries
this license (the `LICENSE` file of hypothesis/client at that commit, verbatim):

> Copyright (c) 2013-2019 Hypothes.is Project and contributors
>
> Redistribution and use in source and binary forms, with or without
> modification, are permitted provided that the following conditions are met:
>
> 1. Redistributions of source code must retain the above copyright notice, this
>    list of conditions and the following disclaimer.
> 2. Redistributions in binary form must reproduce the above copyright notice,
>    this list of conditions and the following disclaimer in the documentation
>    and/or other materials provided with the distribution.
>
> THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
> ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
> WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
> DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
> ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
> (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
> LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
> ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
> (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
> SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
>
>
> Subcomponents
>
> The project includes a number of subcomponents with separate
> copyright notices and license terms. Your use of the code for the these
> subcomponents is subject to the terms and conditions of the following licenses.
>
> For the annotator subcomponent:
>
>  Copyright 2012 Aron Carroll, Rufus Pollock, and Nick Stenning.
>
>  Permission is hereby granted, free of charge, to any person obtaining a copy
>  of this software and associated documentation files (the "Software"), to deal
>  in the Software without restriction, including without limitation the rights
>  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
>  copies of the Software, and to permit persons to whom the Software is
>  furnished to do so, subject to the following conditions:
>
>  The above copyright notice and this permission notice shall be included in
>  all copies or substantial portions of the Software.
>
>  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
>  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
>  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
>  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
>  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
>  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
>  THE SOFTWARE.

Svelte (Copyright (c) 2016-2026 Svelte Contributors), css-selector-generator,
approx-string-match and path-browserify are under the MIT license:

> Permission is hereby granted, free of charge, to any person obtaining a copy
> of this software and associated documentation files (the "Software"), to deal
> in the Software without restriction, including without limitation the rights
> to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
> copies of the Software, and to permit persons to whom the Software is
> furnished to do so, subject to the following conditions:
>
> The above copyright notice and this permission notice shall be included in all
> copies or substantial portions of the Software.
>
> THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
> IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
> FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
> AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
> LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
> OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
> SOFTWARE.

The server side of the web interface uses jsoup (MIT, listed under the server above) to
remove scripts and `on…` attributes from EPUB documents before they reach the browser.

## Apache-2.0 NOTICE files

Section 4(d) of the Apache License 2.0 requires passing on the NOTICE file of a work
if it has one. We checked the shipped JAR files, the release APK and the npm packages of the web
interface for NOTICE files; found were those of Apache PDFBox, FontBox, PDFBox io,
Apache Commons Logging and OkHttp below (pdfjs-dist and the other npm packages have
none). Netty's project NOTICE applies as well. All are reproduced here:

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

**Apache PDFBox** ships `META-INF/NOTICE` in `pdfbox-3.0.8.jar`:

> Apache PDFBox
> Copyright 2002-2026 The Apache Software Foundation
>
>
> This product includes software developed at
> The Apache Software Foundation (http://www.apache.org/).
> Based on source code contributed to the original PDFBox project.
> Copyright (c) 2002-2007, www.pdfbox.org
>
> Includes the Adobe Glyph List
> Copyright 1997, 1998, 2002, 2007, 2010 Adobe Systems Incorporated.
>
> Includes the Zapf Dingbats Glyph List
> Copyright 2002, 2010 Adobe Systems Incorporated.
>
> Includes the Bidi Mirroring Glyph Property (BidiMirroring-8.0.0.txt)
> Copyright 1991-2015 Unicode, Inc.
>
> Includes parts of TwelveMonkeys ImageIO
> Copyright 2008-2016 Harald Kuhr
>
> Includes the CMYK ICC-profile (CGATS001Compat-v2-micro.icc)
> https://github.com/saucecontrol/Compact-ICC-Profiles
> Released to the public domain under the Creative Commons CC0 license by Clinton Ingram, saucecontrol

**Apache FontBox** ships `META-INF/NOTICE` in `fontbox-3.0.8.jar`:

> Apache FontBox
> Copyright 2008-2026 The Apache Software Foundation
>
>
> This product includes software developed at
> The Apache Software Foundation (http://www.apache.org/).
> Based on source code contributed to the original FontBox project.
> Copyright (c) 2006-2007, www.fontbox.org
>
> Includes the Script Property (Scripts-10.0.0.txt)
> Copyright 2017 Unicode, Inc.

**Apache PDFBox io** ships `META-INF/NOTICE` in `pdfbox-io-3.0.8.jar`:

> Apache PDFBox io
> Copyright 2002-2026 The Apache Software Foundation
>
>
> This product includes software developed at
> The Apache Software Foundation (http://www.apache.org/).

**Apache Commons Logging** ships `META-INF/NOTICE.txt` in `commons-logging-1.4.0.jar`:

> Apache Commons Logging
> Copyright 2001-2026 The Apache Software Foundation
>
> This product includes software developed at
> The Apache Software Foundation (https://www.apache.org/).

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
| [readium CLI](https://github.com/readium/cli) (Readium go-toolkit), 0.11.0 in nixpkgs | BSD-3-Clause | The server starts `readium serve` as a local child process (127.0.0.1 only, only for `MEDIEN_DIR`) to serve EPUB files as a Readium Web Publication for the web reader (PDFs are shown with PDF.js). It is not part of this repository; the Nix package takes it from nixpkgs, outside Nix you install it yourself and set `READIUM` to its path. |
| [FFmpeg](https://ffmpeg.org) (`ffprobe`, `ffmpeg`; `ffmpeg-headless` 9.0.2 in nixpkgs) | LGPL-2.1-or-later; the nixpkgs build also enables GPL and version-3 parts (its `meta.license`: LGPL-2.1-or-later, GPL-2.0-or-later, LGPL-3.0-or-later, GPL-3.0-or-later) | The server calls the external programs `ffprobe` (read audiobook metadata, chapters and duration) and `ffmpeg` (extract embedded covers) as separate processes, without a shell. No FFmpeg code is copied into or linked with Liber. The Nix package takes `ffmpeg-headless` from nixpkgs; outside Nix you install FFmpeg yourself or set `FFPROBE`/`FFMPEG` to the programs. |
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
| Vitest | 5.1.2 | MIT |
| @testing-library/svelte | 5.4.2 | MIT |
| jsdom | 31.3.0 | MIT |
| svelte-check | 4.8.2 | MIT |
| TypeScript | 6.0.3 | Apache-2.0 |
| Vite, @sveltejs/vite-plugin-svelte (build tools) | 8.4.6, 7.4.0 | MIT |
