# Rinko licensing

Copyright (C) 2026 advitt

## Rinko and Byakushiki-Avatar

SPDX-License-Identifier: GPL-3.0-or-later

Except for third-party materials, the original code and assets in Rinko/
and Byakushiki-Avatar/ are free software. You can redistribute and modify
them under the GNU General Public License as published by the Free Software
Foundation, either version 3 of the License, or (at your option) any later
version. The same terms apply to original build files in the repository root.

This software is distributed without any warranty, including the implied
warranties of merchantability and fitness for a particular purpose.
See LICENSE for the full GNU General Public License version 3.

## Rinko-rtw

SPDX-License-Identifier: GPL-3.0-only

The original integration code in Rinko-rtw/ is distributed under version 3
of the GNU General Public License only. See Rinko-rtw/package/LICENSE.
Upstream files and patch contexts remain under their original terms.
The dev build modifies the narrative policy and chat UI from rtwKit and
adds the Minecraft bridge and external events support. The dev.107 build uses the upstream Core
binary. The Windows template build patch is applied to rtwKit's Python
scripts during packaging. The older Core patch remains in the repository
for historical builds.

* Rintawa Core https://github.com/martrtr/rintawa/tree/3190d11e95bbc171c49cc22c75a557fbd9cfe1a4
* Rintawa WIT https://github.com/martrtr/rintawa/tree/083e43a52d410709b41ed0f9190f0bab3da246b6
* rtwKit https://github.com/martrtr/rtwKit/tree/fc5566e8b3d58702ad111dd8eb95d5af8c0fdce8

The later-version option above does not extend to GPL-3.0-only components.

## External software

* The Linux installer includes Gson 2.11.0 and FlatLaf 3.6.2 (Apache-2.0).
  Its JAR contains META-INF/NOTICE and META-INF/LICENSE-APACHE-2.0.
  Sources are available at https://github.com/google/gson and
  https://github.com/JFormDesigner/FlatLaf.

* Gradle wrapper (Apache-2.0). See Rinko/gradle/wrapper/GRADLE-LICENSE.txt
and GRADLE-NOTICE.txt for the Gradle distribution terms and notices.
* owo-lib (MIT) https://github.com/wisp-forest/owo-lib
The bundled library includes its license in LICENSE\_owo-lib.
* LuaJ, Endec and Jankson retain their respective MIT notices in
Byakushiki-Avatar/THIRD-PARTY-NOTICES.txt, also included in the Rinko JAR.
* Byakushiki and Minecraft are separate required dependencies. Their source
and binaries are outside this source distribution. No rights to their
code or to external character models are granted by this notice.

