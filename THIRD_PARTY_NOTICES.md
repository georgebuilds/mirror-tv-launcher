# Third-Party Notices

Mirror TV Launcher bundles four static TrueType font pairs in `app/src/main/res/font/` for optional TV UI typography (`appearance.font`). All bundled fonts are licensed under the SIL Open Font License, Version 1.1 (SIL OFL 1.1).

## Profile JSON cursor

`core/src/main/kotlin/com/georgebuilds/tvhome/core/StrictProfileJsonTokens.kt` adapts the strict tokenization behavior of [AOSP JsonReader](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/util/JsonReader.java). Copyright 2010 The Android Open Source Project. The adaptation uses Kotlin, the profile token interface and standard JVM types. It omits lenient mode, value skipping, numeric conversions and Android's string pool. It is distributed under the [Apache License, Version 2.0](licenses/Apache-2.0.txt).

## Bundled Fonts

### Atkinson Hyperlegible Next
- **Files:** `app/src/main/res/font/atkinson_regular.ttf` (38,036 B), `app/src/main/res/font/atkinson_bold.ttf` (38,004 B)
- **Version:** 2.001
- **Upstream repository:** https://github.com/googlefonts/atkinson-hyperlegible-next (commit `7925f50f649b3813257faf2f4c0b381011f434f1`, mirrored via https://github.com/google/fonts/tree/main/ofl/atkinsonhyperlegiblenext)
- **Copyright:** Copyright 2020-2024 The Atkinson Hyperlegible Next Project Authors (https://github.com/googlefonts/atkinson-hyperlegible-next)
- **Reserved Font Name:** None
- **Packaging note:** Static Regular (`wght=400`) and Bold (`wght=700`) instances subsetted with `fontTools` to Latin and Latin-Extended (`U+0020-007E,U+00A0-024F,U+1E00-1EFF,U+2010-2027,U+2030-205E,U+20AC,U+2190-2193,U+2212,U+25CB,U+2713`), preserving OpenType `tnum` (tabular numerals) and `locl`.

### Inter
- **Files:** `app/src/main/res/font/inter_regular.ttf` (84,116 B), `app/src/main/res/font/inter_bold.ttf` (84,608 B)
- **Version:** 4.001
- **Upstream repository:** https://github.com/rsms/inter (commit `66647c0bbbe41a850d79d9c76fb13add3378940f`, mirrored via https://github.com/google/fonts/tree/main/ofl/inter)
- **Copyright:** Copyright 2020 The Inter Project Authors (https://github.com/rsms/inter)
- **Reserved Font Name:** None
- **Packaging note:** Static Regular (`wght=400, opsz=20`) and Bold (`wght=700, opsz=20`) instances subsetted with `fontTools` to Latin and Latin-Extended, preserving OpenType `tnum` (tabular numerals) and `locl`.

### Literata
- **Files:** `app/src/main/res/font/literata_regular.ttf` (85,292 B), `app/src/main/res/font/literata_bold.ttf` (85,460 B)
- **Version:** 3.103
- **Upstream repository:** https://github.com/googlefonts/literata (commit `0c2761b727a1b3a7cffd313c37f0f5163dfc7a63`, mirrored via https://github.com/google/fonts/tree/main/ofl/literata)
- **Copyright:** Copyright 2017 The Literata Project Authors (https://github.com/googlefonts/literata)
- **Reserved Font Name:** None
- **Packaging note:** Static Regular (`wght=400, opsz=18`) and Bold (`wght=700, opsz=18`) instances subsetted with `fontTools` to Latin and Latin-Extended, preserving OpenType `tnum` (tabular numerals), `liga`, `ccmp`, and `locl`.

### IBM Plex Mono
- **Files:** `app/src/main/res/font/plex_mono_regular.ttf` (135,580 B), `app/src/main/res/font/plex_mono_bold.ttf` (137,784 B)
- **Version:** 2.3
- **Upstream repository:** https://github.com/IBM/plex (packaged via https://github.com/googlefonts/plex commit `9ab3b5b3b96325fb20f365ee0804adca92024cbf` and https://github.com/google/fonts/tree/main/ofl/ibmplexmono)
- **Copyright:** Copyright (c) 2017 IBM Corp. with Reserved Font Name "Plex"
- **Reserved Font Name:** "Plex"
- **Packaging note:** Bundled as unmodified upstream static TrueType binaries (`IBMPlexMono-Regular.ttf` and `IBMPlexMono-Bold.ttf`) to preserve the Reserved Font Name "Plex" under SIL OFL 1.1 Condition 3.

---

## SIL Open Font License, Version 1.1

```text
-----------------------------------------------------------
SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007
-----------------------------------------------------------

PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide
development of collaborative font projects, to support the font creation
efforts of academic and linguistic communities, and to provide a free and
open framework in which fonts may be shared and improved in partnership
with others.

The OFL allows the licensed fonts to be used, studied, modified and
redistributed freely as long as they are not sold by themselves. The
fonts, including any derivative works, can be bundled, embedded,
redistributed and/or sold with any software provided that any reserved
names are not used by derivative works. The fonts and derivatives,
however, cannot be released under any other type of license. The
requirement for fonts to remain under this license does not apply
to any document created using the fonts or their derivatives.

DEFINITIONS
"Font Software" refers to the set of files released by the Copyright
Holder(s) under this license and clearly marked as such. This may
include source files, build scripts and documentation.

"Reserved Font Name" refers to any names specified as such after the
copyright statement(s).

"Original Version" refers to the collection of Font Software components as
distributed by the Copyright Holder(s).

"Modified Version" refers to any derivative made by adding to, deleting,
or substituting -- in part or in whole -- any of the components of the
Original Version, by changing formats or by porting the Font Software to a
new environment.

"Author" refers to any designer, engineer, programmer, technical
writer or other person who contributed to the Font Software.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining
a copy of the Font Software, to use, study, copy, merge, embed, modify,
redistribute, and sell modified and unmodified copies of the Font
Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components,
in Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled,
redistributed and/or sold with any software, provided that each copy
contains the above copyright notice and this license. These can be
included either as stand-alone text files, human-readable headers or
in the appropriate machine-readable metadata fields within text or
binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font
Name(s) unless explicit written permission is granted by the corresponding
Copyright Holder. This restriction only applies to the primary font name as
presented to the users.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font
Software shall not be used to promote, endorse or advertise any
Modified Version, except to acknowledge the contribution(s) of the
Copyright Holder(s) and the Author(s) or with their explicit written
permission.

5) The Font Software, modified or unmodified, in part or in whole,
must be distributed entirely under this license, and must not be
distributed under any other license. The requirement for fonts to remain
under this license does not apply to any document created using the Font
Software.

TERMINATION
This license becomes null and void if any of the above conditions are
not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO ANY WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT
OF COPYRIGHT, PATENT, TRADEMARK, OR OTHER RIGHT. IN NO EVENT SHALL THE
COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
INCLUDING ANY GENERAL, SPECIAL, INDIRECT, INCIDENTAL, OR CONSEQUENTIAL
DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF THE USE OR INABILITY TO USE THE FONT SOFTWARE OR FROM
OTHER DEALINGS IN THE FONT SOFTWARE.
```
